#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define LOG_TAG "LlamaStudioJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backend_init_flag;

struct LlamaSessionHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::atomic<bool> abort_flag{false};
    int32_t n_ctx = 4096;
    int32_t n_batch = 512;
    std::vector<llama_token> cached_tokens;
    // Vision projector (mmproj); null for text-only models.
    mtmd_context * mctx = nullptr;
};

bool abort_callback_fn(void * data) {
    if (!data) {
        return false;
    }
    auto * handle = static_cast<LlamaSessionHandle *>(data);
    return handle->abort_flag.load(std::memory_order_relaxed);
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (!jstr) {
        return {};
    }
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

std::string escape_json(const std::string & input) {
    std::string out;
    out.reserve(input.size() + 16);
    for (unsigned char c : input) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[7];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

std::string format_chat_fallback(
    const std::vector<std::string> & roles,
    const std::vector<std::string> & contents
) {
    std::string prompt;
    for (size_t i = 0; i < roles.size(); ++i) {
        prompt += "<|im_start|>";
        prompt += roles[i];
        prompt += "\n";
        prompt += contents[i];
        prompt += "<|im_end|>\n";
    }
    prompt += "<|im_start|>assistant\n";
    return prompt;
}

std::string apply_chat_template(
    const llama_model * model,
    const std::vector<std::string> & roles,
    const std::vector<std::string> & contents
) {
    std::vector<llama_chat_message> messages;
    messages.reserve(roles.size());
    size_t estimated_len = 256;
    for (size_t i = 0; i < roles.size(); ++i) {
        messages.push_back(llama_chat_message{roles[i].c_str(), contents[i].c_str()});
        estimated_len += roles[i].size() + contents[i].size() + 32;
    }

    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl || std::strlen(tmpl) == 0) {
        return format_chat_fallback(roles, contents);
    }

    std::vector<char> formatted(estimated_len * 2);
    int32_t res = llama_chat_apply_template(
        tmpl,
        messages.data(),
        messages.size(),
        true,
        formatted.data(),
        static_cast<int32_t>(formatted.size())
    );

    if (res > static_cast<int32_t>(formatted.size())) {
        formatted.resize(static_cast<size_t>(res) + 1);
        res = llama_chat_apply_template(
            tmpl,
            messages.data(),
            messages.size(),
            true,
            formatted.data(),
            static_cast<int32_t>(formatted.size())
        );
    }

    if (res < 0) {
        LOGW("Model chat template unsupported by built-in formatter; falling back to ChatML.");
        return format_chat_fallback(roles, contents);
    }

    return std::string(formatted.data(), static_cast<size_t>(res));
}

bool emit_bytes_to_kotlin(
    JNIEnv * env,
    jobject callback,
    jmethodID on_token_bytes_method,
    const char * data,
    size_t len
) {
    if (len == 0) {
        return true;
    }
    jbyteArray jbytes = env->NewByteArray(static_cast<jsize>(len));
    if (!jbytes) {
        return false;
    }
    env->SetByteArrayRegion(
        jbytes,
        0,
        static_cast<jsize>(len),
        reinterpret_cast<const jbyte *>(data)
    );
    env->CallVoidMethod(callback, on_token_bytes_method, jbytes);
    env->DeleteLocalRef(jbytes);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeLoadModel(
    JNIEnv * env,
    jobject /* thiz */,
    jstring jmodel_path,
    jint n_ctx,
    jint n_threads,
    jint n_batch
) {
    std::call_once(g_backend_init_flag, []() {
        llama_backend_init();
        LOGI("Initialized llama.cpp backend version: %s", llama_version());
    });

    const std::string model_path = jstring_to_utf8(env, jmodel_path);
    if (model_path.empty()) {
        LOGE("Model path is empty");
        return 0;
    }

    auto * handle = new LlamaSessionHandle();
    handle->n_ctx = std::max<int32_t>(512, n_ctx);
    handle->n_batch = std::clamp<int32_t>(n_batch, 64, handle->n_ctx);

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;  // CPU execution with ARM NEON/dot-product kernels

    LOGI("Loading GGUF model: %s (n_ctx=%d, n_threads=%d, n_batch=%d)",
         model_path.c_str(), handle->n_ctx, n_threads, handle->n_batch);

    handle->model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (!handle->model) {
        LOGE("Failed to load GGUF model from %s", model_path.c_str());
        delete handle;
        return 0;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(handle->n_ctx);
    ctx_params.n_batch = static_cast<uint32_t>(handle->n_batch);
    ctx_params.n_ubatch = static_cast<uint32_t>(std::min<int32_t>(handle->n_batch, 256));
    ctx_params.n_threads = std::max<int32_t>(1, n_threads);
    ctx_params.n_threads_batch = std::max<int32_t>(1, n_threads);
    ctx_params.abort_callback = abort_callback_fn;
    ctx_params.abort_callback_data = handle;
    ctx_params.no_perf = true;

    handle->ctx = llama_init_from_model(handle->model, ctx_params);
    if (!handle->ctx) {
        LOGE("Failed to create llama_context");
        llama_model_free(handle->model);
        delete handle;
        return 0;
    }

    handle->vocab = llama_model_get_vocab(handle->model);
    if (!handle->vocab) {
        LOGE("Failed to retrieve model vocab");
        llama_free(handle->ctx);
        llama_model_free(handle->model);
        delete handle;
        return 0;
    }

    LOGI("Model loaded successfully");
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeUnloadModel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle_ptr
) {
    if (handle_ptr == 0) {
        return;
    }
    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    handle->abort_flag.store(true, std::memory_order_relaxed);
    handle->cached_tokens.clear();
    if (handle->mctx) {
        mtmd_free(handle->mctx);
        handle->mctx = nullptr;
    }
    if (handle->ctx) {
        llama_free(handle->ctx);
        handle->ctx = nullptr;
    }
    if (handle->model) {
        llama_model_free(handle->model);
        handle->model = nullptr;
    }
    delete handle;
    LOGI("Unloaded model and freed native resources");
}

JNIEXPORT void JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeClearKvCache(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle_ptr
) {
    if (handle_ptr == 0) {
        return;
    }
    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    if (handle->ctx) {
        llama_memory_clear(llama_get_memory(handle->ctx), true);
    }
    handle->cached_tokens.clear();
}

JNIEXPORT void JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeCancelGeneration(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle_ptr
) {
    if (handle_ptr == 0) {
        return;
    }
    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    handle->abort_flag.store(true, std::memory_order_relaxed);
}

// Loads a vision projector (mmproj GGUF) for the loaded model. Returns true when the
// projector loaded and supports image input. Runs on CPU on Android.
JNIEXPORT jboolean JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeLoadProjector(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle_ptr,
    jstring jmmproj_path,
    jint n_threads,
    jboolean use_gpu
) {
    if (handle_ptr == 0) {
        return JNI_FALSE;
    }
    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    if (handle->mctx) {
        mtmd_free(handle->mctx);
        handle->mctx = nullptr;
    }
    const std::string path = jstring_to_utf8(env, jmmproj_path);
    if (path.empty()) {
        return JNI_FALSE;
    }
    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = use_gpu == JNI_TRUE;
    params.n_threads = std::max<int32_t>(1, n_threads);
    params.print_timings = false;
    handle->mctx = mtmd_init_from_file(path.c_str(), handle->model, params);
    if (!handle->mctx) {
        LOGE("Failed to load vision projector %s", path.c_str());
        return JNI_FALSE;
    }
    if (!mtmd_support_vision(handle->mctx)) {
        LOGW("Projector %s has no vision support", path.c_str());
        mtmd_free(handle->mctx);
        handle->mctx = nullptr;
        return JNI_FALSE;
    }
    llama_memory_clear(llama_get_memory(handle->ctx), true);
    handle->cached_tokens.clear();
    LOGI("Vision projector loaded");
    return JNI_TRUE;
}

// The marker that stands for one image inside message text.
JNIEXPORT jstring JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeMediaMarker(
    JNIEnv * env,
    jobject /* thiz */
) {
    return env->NewStringUTF(mtmd_default_marker());
}

JNIEXPORT jstring JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeGetModelInfoJson(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle_ptr
) {
    if (handle_ptr == 0) {
        return env->NewStringUTF("{}");
    }
    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    char desc_buf[256] = {0};
    llama_model_desc(handle->model, desc_buf, sizeof(desc_buf));
    const uint64_t model_size = llama_model_size(handle->model);
    const uint64_t n_params = llama_model_n_params(handle->model);
    const int32_t n_ctx_train = llama_model_n_ctx_train(handle->model);
    const uint32_t active_ctx = llama_n_ctx(handle->ctx);
    const char * tmpl = llama_model_chat_template(handle->model, nullptr);
    const bool has_template = (tmpl != nullptr && std::strlen(tmpl) > 0);

    std::string json = "{";
    json += "\"description\":\"" + escape_json(desc_buf) + "\",";
    json += "\"sizeBytes\":" + std::to_string(model_size) + ",";
    json += "\"paramCount\":" + std::to_string(n_params) + ",";
    json += "\"trainContext\":" + std::to_string(n_ctx_train) + ",";
    json += "\"activeContext\":" + std::to_string(active_ctx) + ",";
    json += "\"hasChatTemplate\":" + std::string(has_template ? "true" : "false") + ",";
    json += "\"supportsVision\":" + std::string(handle->mctx ? "true" : "false") + ",";
    json += "\"llamaVersion\":\"" + escape_json(llama_version()) + "\"";
    json += "}";

    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jint JNICALL
Java_com_localaistudio_app_engine_LlamaNative_nativeGenerateChat(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle_ptr,
    jobjectArray jroles,
    jobjectArray jcontents,
    jobjectArray jimages,
    jobjectArray jstop_sequences,
    jstring jgrammar_gbnf,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jfloat min_p,
    jfloat repeat_penalty,
    jint max_tokens,
    jint seed,
    jobject callback
) {
    if (handle_ptr == 0 || !callback || !jroles || !jcontents) {
        return -1;
    }

    auto * handle = reinterpret_cast<LlamaSessionHandle *>(handle_ptr);
    handle->abort_flag.store(false, std::memory_order_relaxed);

    jclass cb_class = env->GetObjectClass(callback);
    jmethodID on_token_bytes = env->GetMethodID(cb_class, "onTokenBytes", "([B)V");
    jmethodID on_complete = env->GetMethodID(cb_class, "onComplete", "(IIJJ)V");
    jmethodID on_error = env->GetMethodID(cb_class, "onError", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cb_class);

    if (!on_token_bytes || !on_complete || !on_error) {
        LOGE("Failed to resolve TokenCallback JNI methods");
        return -2;
    }

    auto notify_error = [&](const std::string & msg) {
        jstring jmsg = env->NewStringUTF(msg.c_str());
        env->CallVoidMethod(callback, on_error, jmsg);
        env->DeleteLocalRef(jmsg);
    };

    const jsize n_roles = env->GetArrayLength(jroles);
    const jsize n_contents = env->GetArrayLength(jcontents);
    if (n_roles != n_contents || n_roles <= 0) {
        notify_error("Invalid chat message arrays");
        return -3;
    }

    std::vector<std::string> roles;
    std::vector<std::string> contents;
    roles.reserve(static_cast<size_t>(n_roles));
    contents.reserve(static_cast<size_t>(n_contents));
    for (jsize i = 0; i < n_roles; ++i) {
        auto jrole = static_cast<jstring>(env->GetObjectArrayElement(jroles, i));
        auto jcontent = static_cast<jstring>(env->GetObjectArrayElement(jcontents, i));
        roles.push_back(jstring_to_utf8(env, jrole));
        contents.push_back(jstring_to_utf8(env, jcontent));
        env->DeleteLocalRef(jrole);
        env->DeleteLocalRef(jcontent);
    }

    // Encoded image files (PNG/JPEG/...), in the order their markers appear in the prompt.
    std::vector<std::vector<unsigned char>> images;
    if (jimages) {
        const jsize n_images = env->GetArrayLength(jimages);
        for (jsize i = 0; i < n_images; ++i) {
            auto jimg = static_cast<jbyteArray>(env->GetObjectArrayElement(jimages, i));
            if (!jimg) {
                continue;
            }
            const jsize len = env->GetArrayLength(jimg);
            std::vector<unsigned char> buf(static_cast<size_t>(len));
            env->GetByteArrayRegion(jimg, 0, len, reinterpret_cast<jbyte *>(buf.data()));
            env->DeleteLocalRef(jimg);
            images.push_back(std::move(buf));
        }
    }
    const bool use_media = !images.empty();
    if (use_media && !handle->mctx) {
        notify_error("This model has no vision projector loaded. Attach an mmproj file to the model in Models.");
        return -8;
    }

    std::vector<std::string> stop_sequences;
    if (jstop_sequences) {
        const jsize n_stops = env->GetArrayLength(jstop_sequences);
        for (jsize i = 0; i < n_stops; ++i) {
            auto jstop = static_cast<jstring>(env->GetObjectArrayElement(jstop_sequences, i));
            std::string stop = jstring_to_utf8(env, jstop);
            if (!stop.empty()) {
                stop_sequences.push_back(std::move(stop));
            }
            env->DeleteLocalRef(jstop);
        }
    }

    const std::string grammar_gbnf = jstring_to_utf8(env, jgrammar_gbnf);

    const std::string prompt = apply_chat_template(handle->model, roles, contents);

    std::vector<llama_token> prompt_tokens;
    if (!use_media) {

    // Tokenize formatted prompt
    int32_t n_prompt_tokens = -llama_tokenize(
        handle->vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        nullptr,
        0,
        true,
        true
    );
    if (n_prompt_tokens <= 0) {
        notify_error("Failed to tokenize prompt");
        return -4;
    }

    prompt_tokens.resize(static_cast<size_t>(n_prompt_tokens));
    if (llama_tokenize(
            handle->vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(),
            static_cast<int32_t>(prompt_tokens.size()),
            true,
            true) < 0) {
        notify_error("Prompt tokenization failed");
        return -5;
    }

    // Keep prompt safely within context window
    const int32_t max_prompt_len = std::max<int32_t>(128, handle->n_ctx - 64);
    if (static_cast<int32_t>(prompt_tokens.size()) > max_prompt_len) {
        const size_t keep_tail = static_cast<size_t>(max_prompt_len - 1);
        std::vector<llama_token> trimmed;
        trimmed.reserve(static_cast<size_t>(max_prompt_len));
        trimmed.push_back(prompt_tokens.front());
        trimmed.insert(
            trimmed.end(),
            prompt_tokens.end() - static_cast<std::ptrdiff_t>(keep_tail),
            prompt_tokens.end()
        );
        prompt_tokens = std::move(trimmed);
    }
    }  // !use_media

    // Build sampler chain matching AI Studio parameters (including optional GBNF grammar)
    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    if (!grammar_gbnf.empty()) {
        llama_sampler * grammar_smpl = llama_sampler_init_grammar(
            handle->vocab,
            grammar_gbnf.c_str(),
            "root"
        );
        if (!grammar_smpl) {
            llama_sampler_free(smpl);
            notify_error("Invalid GBNF grammar syntax. Check rule definitions and 'root ::='.");
            return -7;
        }
        llama_sampler_chain_add(smpl, grammar_smpl);
    }

    if (top_k > 0) {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(top_k));
    }
    if (top_p > 0.0f && top_p < 1.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    }
    if (min_p > 0.0f && min_p < 1.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(min_p, 1));
    }
    if (repeat_penalty > 1.0001f) {
        llama_sampler_chain_add(
            smpl,
            llama_sampler_init_penalties(
                llama_vocab_n_tokens(handle->vocab),
                64,
                repeat_penalty,
                0.0f,
                0.0f
            )
        );
    }
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        const uint32_t effective_seed =
            seed >= 0 ? static_cast<uint32_t>(seed) : LLAMA_DEFAULT_SEED;
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(effective_seed));
    }

    // Reuse shared KV-cache prefix across multi-turn conversations when supported
    llama_memory_t mem = llama_get_memory(handle->ctx);
    if (use_media) {
        // Image token positions don't map to text tokens, so media turns always start fresh.
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
    }
    const size_t max_reuse = use_media ? 0 : std::min(
        handle->cached_tokens.size(),
        prompt_tokens.size() > 1 ? prompt_tokens.size() - 1 : 0
    );
    size_t common_prefix = 0;
    while (common_prefix < max_reuse &&
           handle->cached_tokens[common_prefix] == prompt_tokens[common_prefix]) {
        common_prefix++;
    }

    int32_t prefill_start = 0;
    if (common_prefix > 0) {
        if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common_prefix), -1)) {
            prefill_start = static_cast<int32_t>(common_prefix);
            handle->cached_tokens.resize(common_prefix);
            LOGI("Reused %zu KV-cache prefix tokens (prefilling %zu new tokens)",
                 common_prefix, prompt_tokens.size() - common_prefix);
        } else {
            llama_memory_clear(mem, true);
            handle->cached_tokens.clear();
        }
    } else if (!use_media) {
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
    }

    llama_batch_ext * batch = llama_batch_ext_init(handle->ctx);
    if (!batch) {
        llama_sampler_free(smpl);
        notify_error("Failed to allocate native batch");
        return -6;
    }

    const auto t_start = std::chrono::steady_clock::now();

    // Prefill only uncached prompt tokens in chunks of n_batch
    int32_t total_prompt = static_cast<int32_t>(prompt_tokens.size());
    int32_t prefill_rc = 0;
    llama_pos media_n_past = 0;
    if (use_media) {
        std::vector<mtmd_bitmap *> bitmaps;
        bool decode_ok = true;
        for (size_t i = 0; i < images.size(); ++i) {
            mtmd_helper_bitmap_wrapper w = mtmd_helper_bitmap_init_from_buf(
                handle->mctx, images[i].data(), images[i].size(), false, mtmd_helper_init_opt_default());
            if (w.video_ctx) {
                mtmd_helper_video_free(w.video_ctx);
            }
            if (!w.bitmap) {
                decode_ok = false;
                break;
            }
            bitmaps.push_back(w.bitmap);
        }
        mtmd_input_chunks * chunks = mtmd_input_chunks_init();
        int32_t tok_rc = -1;
        if (decode_ok) {
            mtmd_input_text text{prompt.c_str(), prompt.size(), true, true};
            tok_rc = mtmd_tokenize(handle->mctx, chunks, &text, bitmaps.data(), bitmaps.size());
        }
        for (auto * b : bitmaps) {
            mtmd_bitmap_free(b);
        }
        std::string media_error;
        if (!decode_ok) {
            media_error = "Could not read one of the attached images (supported: PNG, JPEG, BMP, GIF).";
        } else if (tok_rc == 1) {
            media_error = "Image count doesn't match the image markers in the conversation.";
        } else if (tok_rc != 0) {
            media_error = "Failed to preprocess the attached image (code " + std::to_string(tok_rc) + ").";
        } else if (mtmd_helper_get_n_pos(chunks) > handle->n_ctx - 64) {
            media_error = "The conversation with its images is longer than the context window. Increase the context length or start a new prompt.";
        }
        if (media_error.empty()) {
            total_prompt = static_cast<int32_t>(mtmd_helper_get_n_tokens(chunks));
            prefill_rc = mtmd_helper_eval_chunks(
                handle->mctx, handle->ctx, chunks, 0, 0, handle->n_batch, true, &media_n_past);
        }
        mtmd_input_chunks_free(chunks);
        if (!media_error.empty()) {
            llama_sampler_free(smpl);
            llama_batch_ext_free(batch);
            notify_error(media_error);
            return -9;
        }
    }
    for (int32_t offset = prefill_start; !use_media && offset < total_prompt; offset += handle->n_batch) {
        if (handle->abort_flag.load(std::memory_order_relaxed)) {
            prefill_rc = 2;
            break;
        }
        const int32_t chunk_end = std::min<int32_t>(offset + handle->n_batch, total_prompt);
        llama_batch_ext_clear(batch);
        for (int32_t i = offset; i < chunk_end; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, prompt_tokens[static_cast<size_t>(i)]);
            if (idx < 0) {
                prefill_rc = -1;
                break;
            }
            const llama_pos pos = i;
            llama_batch_ext_set_pos(batch, idx, &pos);
            llama_batch_ext_set_output_logits(batch, idx, (i == total_prompt - 1));
        }
        if (prefill_rc != 0) {
            break;
        }
        prefill_rc = llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (prefill_rc != 0) {
            break;
        }
        handle->cached_tokens.insert(
            handle->cached_tokens.end(),
            prompt_tokens.begin() + offset,
            prompt_tokens.begin() + chunk_end
        );
    }

    if (prefill_rc != 0) {
        // Clear KV tracking if prefill aborted or failed so next turn starts clean
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
        llama_sampler_free(smpl);
        llama_batch_ext_free(batch);
        if (!handle->abort_flag.load(std::memory_order_relaxed)) {
            notify_error("Prompt evaluation failed (code " + std::to_string(prefill_rc) + ")");
            return prefill_rc;
        }
        env->CallVoidMethod(callback, on_complete, total_prompt, 0, static_cast<jlong>(0), static_cast<jlong>(0));
        return 0;
    }

    int32_t n_cur = use_media ? static_cast<int32_t>(media_n_past) : total_prompt;
    int32_t n_generated = 0;
    int64_t ttft_ms = 0;
    const int32_t token_budget = std::max<int32_t>(1, max_tokens);
    std::string tail_window;
    size_t max_stop_len = 0;
    for (const auto & s : stop_sequences) {
        max_stop_len = std::max(max_stop_len, s.size());
    }

    // Autoregressive generation loop
    while (!handle->abort_flag.load(std::memory_order_relaxed) &&
           n_generated < token_budget &&
           n_cur < handle->n_ctx) {

        const llama_token next_token = llama_sampler_sample(smpl, handle->ctx, -1);
        if (llama_vocab_is_eog(handle->vocab, next_token)) {
            break;
        }

        if (n_generated == 0) {
            const auto t_first = std::chrono::steady_clock::now();
            ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_first - t_start).count();
        }
        n_generated++;

        char stack_buf[256];
        int32_t piece_len = llama_token_to_piece(
            handle->vocab,
            next_token,
            stack_buf,
            static_cast<int32_t>(sizeof(stack_buf)),
            0,
            false
        );

        std::string piece;
        if (piece_len >= 0) {
            piece.assign(stack_buf, static_cast<size_t>(piece_len));
        } else {
            const size_t needed = static_cast<size_t>(-piece_len);
            std::vector<char> heap_buf(needed);
            piece_len = llama_token_to_piece(
                handle->vocab,
                next_token,
                heap_buf.data(),
                static_cast<int32_t>(heap_buf.size()),
                0,
                false
            );
            if (piece_len > 0) {
                piece.assign(heap_buf.data(), static_cast<size_t>(piece_len));
            }
        }

        bool hit_stop = false;
        if (!piece.empty()) {
            if (!stop_sequences.empty()) {
                tail_window += piece;
                for (const auto & stop : stop_sequences) {
                    if (tail_window.size() >= stop.size() &&
                        tail_window.find(stop) != std::string::npos) {
                        hit_stop = true;
                        break;
                    }
                }
                if (tail_window.size() > max_stop_len * 2 + 64) {
                    tail_window.erase(0, tail_window.size() - (max_stop_len + 32));
                }
            }
            if (hit_stop) {
                break;
            }
            if (!emit_bytes_to_kotlin(env, callback, on_token_bytes, piece.data(), piece.size())) {
                break;
            }
        }

        // Decode newly sampled token for next step
        llama_batch_ext_clear(batch);
        const int32_t idx = llama_batch_ext_add_token(batch, 0, next_token);
        if (idx < 0) {
            break;
        }
        const llama_pos pos = n_cur;
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, idx, true);

        const int32_t rc = llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (rc != 0) {
            break;
        }
        if (!use_media) {
            handle->cached_tokens.push_back(next_token);
        }
        n_cur++;
    }

    const auto t_end = std::chrono::steady_clock::now();
    const int64_t total_ms =
        std::chrono::duration_cast<std::chrono::milliseconds>(t_end - t_start).count();

    llama_sampler_free(smpl);
    llama_batch_ext_free(batch);

    env->CallVoidMethod(
        callback,
        on_complete,
        static_cast<jint>(total_prompt),
        static_cast<jint>(n_generated),
        static_cast<jlong>(ttft_ms),
        static_cast<jlong>(total_ms)
    );

    return 0;
}

}  // extern "C"
