#include "LlamaBridge.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {

std::once_flag g_backend_init_flag;

struct AppleLlamaHandle {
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
    if (!data) return false;
    return static_cast<AppleLlamaHandle *>(data)->abort_flag.load(std::memory_order_relaxed);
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
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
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
        prompt += "<|im_start|>" + roles[i] + "\n" + contents[i] + "<|im_end|>\n";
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
    size_t estimated = 256;
    for (size_t i = 0; i < roles.size(); ++i) {
        messages.push_back(llama_chat_message{roles[i].c_str(), contents[i].c_str()});
        estimated += roles[i].size() + contents[i].size() + 32;
    }

    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl || std::strlen(tmpl) == 0) {
        return format_chat_fallback(roles, contents);
    }

    std::vector<char> formatted(estimated * 2);
    int32_t res = llama_chat_apply_template(
        tmpl, messages.data(), messages.size(), true,
        formatted.data(), static_cast<int32_t>(formatted.size())
    );
    if (res > static_cast<int32_t>(formatted.size())) {
        formatted.resize(static_cast<size_t>(res) + 1);
        res = llama_chat_apply_template(
            tmpl, messages.data(), messages.size(), true,
            formatted.data(), static_cast<int32_t>(formatted.size())
        );
    }
    if (res < 0) {
        return format_chat_fallback(roles, contents);
    }
    return std::string(formatted.data(), static_cast<size_t>(res));
}

}  // namespace

extern "C" {

void * las_load_model(
    const char * model_path,
    int32_t n_ctx,
    int32_t n_threads,
    int32_t n_batch,
    int32_t n_gpu_layers
) {
    if (!model_path || std::strlen(model_path) == 0) {
        return nullptr;
    }

    std::call_once(g_backend_init_flag, []() {
        llama_backend_init();
    });

    auto * handle = new AppleLlamaHandle();
    handle->n_ctx = std::max<int32_t>(512, n_ctx);
    handle->n_batch = std::clamp<int32_t>(n_batch, 64, handle->n_ctx);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = n_gpu_layers;

    handle->model = llama_model_load_from_file(model_path, mparams);
    if (!handle->model) {
        delete handle;
        return nullptr;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(handle->n_ctx);
    cparams.n_batch = static_cast<uint32_t>(handle->n_batch);
    cparams.n_ubatch = static_cast<uint32_t>(std::min<int32_t>(handle->n_batch, 512));
    cparams.n_threads = std::max<int32_t>(1, n_threads);
    cparams.n_threads_batch = std::max<int32_t>(1, n_threads);
    cparams.abort_callback = abort_callback_fn;
    cparams.abort_callback_data = handle;
    cparams.no_perf = true;

    handle->ctx = llama_init_from_model(handle->model, cparams);
    if (!handle->ctx) {
        llama_model_free(handle->model);
        delete handle;
        return nullptr;
    }

    handle->vocab = llama_model_get_vocab(handle->model);
    if (!handle->vocab) {
        llama_free(handle->ctx);
        llama_model_free(handle->model);
        delete handle;
        return nullptr;
    }

    return handle;
}

void las_unload_model(void * raw_handle) {
    if (!raw_handle) return;
    auto * handle = static_cast<AppleLlamaHandle *>(raw_handle);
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
}

void las_clear_kv_cache(void * raw_handle) {
    if (!raw_handle) return;
    auto * handle = static_cast<AppleLlamaHandle *>(raw_handle);
    if (handle->ctx) {
        llama_memory_clear(llama_get_memory(handle->ctx), true);
    }
    handle->cached_tokens.clear();
}

void las_cancel_generation(void * raw_handle) {
    if (!raw_handle) return;
    static_cast<AppleLlamaHandle *>(raw_handle)->abort_flag.store(true, std::memory_order_relaxed);
}

bool las_load_projector(void * raw_handle, const char * mmproj_path, int32_t n_threads, bool use_gpu) {
    if (!raw_handle || !mmproj_path || std::strlen(mmproj_path) == 0) return false;
    auto * handle = static_cast<AppleLlamaHandle *>(raw_handle);
    if (handle->mctx) {
        mtmd_free(handle->mctx);
        handle->mctx = nullptr;
    }
    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = use_gpu;
    params.n_threads = std::max<int32_t>(1, n_threads);
    params.print_timings = false;
    handle->mctx = mtmd_init_from_file(mmproj_path, handle->model, params);
    if (!handle->mctx) return false;
    if (!mtmd_support_vision(handle->mctx)) {
        mtmd_free(handle->mctx);
        handle->mctx = nullptr;
        return false;
    }
    llama_memory_clear(llama_get_memory(handle->ctx), true);
    handle->cached_tokens.clear();
    return true;
}

const char * las_media_marker(void) {
    return mtmd_default_marker();
}

char * las_get_model_info_json(void * raw_handle) {
    if (!raw_handle) {
        return strdup("{}");
    }
    auto * handle = static_cast<AppleLlamaHandle *>(raw_handle);
    char desc_buf[256] = {0};
    llama_model_desc(handle->model, desc_buf, sizeof(desc_buf));
    const uint64_t size_bytes = llama_model_size(handle->model);
    const uint64_t param_count = llama_model_n_params(handle->model);
    const int32_t train_ctx = llama_model_n_ctx_train(handle->model);
    const uint32_t active_ctx = llama_n_ctx(handle->ctx);
    const char * tmpl = llama_model_chat_template(handle->model, nullptr);
    const bool has_template = (tmpl != nullptr && std::strlen(tmpl) > 0);

    std::string json = "{";
    json += "\"description\":\"" + escape_json(desc_buf) + "\",";
    json += "\"sizeBytes\":" + std::to_string(size_bytes) + ",";
    json += "\"paramCount\":" + std::to_string(param_count) + ",";
    json += "\"trainContext\":" + std::to_string(train_ctx) + ",";
    json += "\"activeContext\":" + std::to_string(active_ctx) + ",";
    json += "\"hasChatTemplate\":" + std::string(has_template ? "true" : "false") + ",";
    json += "\"supportsVision\":" + std::string(handle->mctx ? "true" : "false") + ",";
    json += "\"llamaVersion\":\"" + escape_json(llama_version()) + "\"";
    json += "}";
    return strdup(json.c_str());
}

void las_free_string(char * str) {
    if (str) {
        std::free(str);
    }
}

int32_t las_generate_chat(
    void * raw_handle,
    const char * const * roles_c,
    const char * const * contents_c,
    int32_t n_messages,
    const uint8_t * const * image_data,
    const size_t * image_sizes,
    int32_t n_images,
    const char * const * stop_sequences_c,
    int32_t n_stop_sequences,
    const char * grammar_gbnf_c,
    float temperature,
    float top_p,
    int32_t top_k,
    float min_p,
    float repeat_penalty,
    int32_t max_tokens,
    int32_t seed,
    las_token_cb on_token,
    las_complete_cb on_complete,
    las_error_cb on_error,
    void * user_data
) {
    if (!raw_handle || !roles_c || !contents_c || n_messages <= 0) {
        if (on_error) on_error("Invalid generation parameters", user_data);
        return -1;
    }

    auto * handle = static_cast<AppleLlamaHandle *>(raw_handle);
    handle->abort_flag.store(false, std::memory_order_relaxed);

    std::vector<std::string> roles;
    std::vector<std::string> contents;
    roles.reserve(static_cast<size_t>(n_messages));
    contents.reserve(static_cast<size_t>(n_messages));
    for (int32_t i = 0; i < n_messages; ++i) {
        roles.emplace_back(roles_c[i] ? roles_c[i] : "");
        contents.emplace_back(contents_c[i] ? contents_c[i] : "");
    }

    const bool use_media = n_images > 0 && image_data && image_sizes;
    if (use_media && !handle->mctx) {
        if (on_error) on_error("This model has no vision projector loaded. Attach an mmproj file to the model in Models.", user_data);
        return -8;
    }

    std::vector<std::string> stop_sequences;
    if (stop_sequences_c && n_stop_sequences > 0) {
        for (int32_t i = 0; i < n_stop_sequences; ++i) {
            if (stop_sequences_c[i] && std::strlen(stop_sequences_c[i]) > 0) {
                stop_sequences.emplace_back(stop_sequences_c[i]);
            }
        }
    }

    const std::string grammar_gbnf = grammar_gbnf_c ? grammar_gbnf_c : "";
    const std::string prompt = apply_chat_template(handle->model, roles, contents);

    std::vector<llama_token> prompt_tokens;
    if (!use_media) {
    int32_t n_prompt_tokens = -llama_tokenize(
        handle->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
        nullptr, 0, true, true
    );
    if (n_prompt_tokens <= 0) {
        if (on_error) on_error("Failed to tokenize prompt", user_data);
        return -4;
    }

    prompt_tokens.resize(static_cast<size_t>(n_prompt_tokens));
    if (llama_tokenize(
            handle->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(), static_cast<int32_t>(prompt_tokens.size()), true, true) < 0) {
        if (on_error) on_error("Prompt tokenization failed", user_data);
        return -5;
    }

    const int32_t max_prompt_len = std::max<int32_t>(128, handle->n_ctx - 64);
    if (static_cast<int32_t>(prompt_tokens.size()) > max_prompt_len) {
        const size_t keep_tail = static_cast<size_t>(max_prompt_len - 1);
        std::vector<llama_token> trimmed;
        trimmed.reserve(static_cast<size_t>(max_prompt_len));
        trimmed.push_back(prompt_tokens.front());
        trimmed.insert(trimmed.end(), prompt_tokens.end() - static_cast<std::ptrdiff_t>(keep_tail), prompt_tokens.end());
        prompt_tokens = std::move(trimmed);
    }
    }  // !use_media

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    if (!grammar_gbnf.empty()) {
        llama_sampler * grammar_smpl = llama_sampler_init_grammar(handle->vocab, grammar_gbnf.c_str(), "root");
        if (!grammar_smpl) {
            llama_sampler_free(smpl);
            if (on_error) on_error("Invalid GBNF grammar syntax.", user_data);
            return -7;
        }
        llama_sampler_chain_add(smpl, grammar_smpl);
    }
    if (top_k > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(top_k));
    if (top_p > 0.0f && top_p < 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    if (min_p > 0.0f && min_p < 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_min_p(min_p, 1));
    if (repeat_penalty > 1.0001f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
            llama_vocab_n_tokens(handle->vocab), 64, repeat_penalty, 0.0f, 0.0f
        ));
    }
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed >= 0 ? static_cast<uint32_t>(seed) : LLAMA_DEFAULT_SEED));
    }

    // Multi-turn KV-cache prefix reuse
    llama_memory_t mem = llama_get_memory(handle->ctx);
    if (use_media) {
        // Image token positions don't map to text tokens, so media turns always start fresh.
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
    }
    const size_t max_reuse = use_media ? 0 : std::min(handle->cached_tokens.size(), prompt_tokens.size() > 1 ? prompt_tokens.size() - 1 : 0);
    size_t common_prefix = 0;
    while (common_prefix < max_reuse && handle->cached_tokens[common_prefix] == prompt_tokens[common_prefix]) {
        common_prefix++;
    }

    int32_t prefill_start = 0;
    if (common_prefix > 0 && llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common_prefix), -1)) {
        prefill_start = static_cast<int32_t>(common_prefix);
        handle->cached_tokens.resize(common_prefix);
    } else if (!use_media) {
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
    }

    llama_batch_ext * batch = llama_batch_ext_init(handle->ctx);
    if (!batch) {
        llama_sampler_free(smpl);
        if (on_error) on_error("Failed to allocate batch", user_data);
        return -6;
    }

    const auto t_start = std::chrono::steady_clock::now();
    int32_t total_prompt = static_cast<int32_t>(prompt_tokens.size());
    int32_t prefill_rc = 0;
    llama_pos media_n_past = 0;
    if (use_media) {
        std::vector<mtmd_bitmap *> bitmaps;
        bool decode_ok = true;
        for (int32_t i = 0; i < n_images; ++i) {
            mtmd_helper_bitmap_wrapper w = mtmd_helper_bitmap_init_from_buf(
                handle->mctx, image_data[i], image_sizes[i], false, mtmd_helper_init_opt_default());
            if (w.video_ctx) mtmd_helper_video_free(w.video_ctx);
            if (!w.bitmap) { decode_ok = false; break; }
            bitmaps.push_back(w.bitmap);
        }
        mtmd_input_chunks * chunks = mtmd_input_chunks_init();
        int32_t tok_rc = -1;
        if (decode_ok) {
            mtmd_input_text text{prompt.c_str(), prompt.size(), true, true};
            tok_rc = mtmd_tokenize(handle->mctx, chunks, &text, bitmaps.data(), bitmaps.size());
        }
        for (auto * b : bitmaps) mtmd_bitmap_free(b);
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
            if (on_error) on_error(media_error.c_str(), user_data);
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
            if (idx < 0) { prefill_rc = -1; break; }
            const llama_pos pos = i;
            llama_batch_ext_set_pos(batch, idx, &pos);
            llama_batch_ext_set_output_logits(batch, idx, (i == total_prompt - 1));
        }
        if (prefill_rc != 0) break;
        prefill_rc = llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (prefill_rc != 0) break;
        handle->cached_tokens.insert(handle->cached_tokens.end(), prompt_tokens.begin() + offset, prompt_tokens.begin() + chunk_end);
    }

    if (prefill_rc != 0) {
        llama_memory_clear(mem, true);
        handle->cached_tokens.clear();
        llama_sampler_free(smpl);
        llama_batch_ext_free(batch);
        if (!handle->abort_flag.load(std::memory_order_relaxed)) {
            if (on_error) on_error("Prompt prefill failed", user_data);
            return prefill_rc;
        }
        if (on_complete) on_complete(total_prompt, 0, 0, 0, user_data);
        return 0;
    }

    int32_t n_cur = use_media ? static_cast<int32_t>(media_n_past) : total_prompt;
    int32_t n_generated = 0;
    int64_t ttft_ms = 0;
    const int32_t token_budget = std::max<int32_t>(1, max_tokens);
    std::string tail_window;
    size_t max_stop_len = 0;
    for (const auto & s : stop_sequences) max_stop_len = std::max(max_stop_len, s.size());

    while (!handle->abort_flag.load(std::memory_order_relaxed) &&
           n_generated < token_budget &&
           n_cur < handle->n_ctx) {
        const llama_token next_token = llama_sampler_sample(smpl, handle->ctx, -1);
        if (llama_vocab_is_eog(handle->vocab, next_token)) break;

        if (n_generated == 0) {
            const auto t_first = std::chrono::steady_clock::now();
            ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_first - t_start).count();
        }
        n_generated++;

        char stack_buf[256];
        int32_t piece_len = llama_token_to_piece(handle->vocab, next_token, stack_buf, static_cast<int32_t>(sizeof(stack_buf)), 0, false);
        std::string piece;
        if (piece_len >= 0) {
            piece.assign(stack_buf, static_cast<size_t>(piece_len));
        } else {
            std::vector<char> heap_buf(static_cast<size_t>(-piece_len));
            piece_len = llama_token_to_piece(handle->vocab, next_token, heap_buf.data(), static_cast<int32_t>(heap_buf.size()), 0, false);
            if (piece_len > 0) piece.assign(heap_buf.data(), static_cast<size_t>(piece_len));
        }

        if (!piece.empty()) {
            if (!stop_sequences.empty()) {
                tail_window += piece;
                bool hit = false;
                for (const auto & stop : stop_sequences) {
                    if (tail_window.size() >= stop.size() && tail_window.find(stop) != std::string::npos) {
                        hit = true;
                        break;
                    }
                }
                if (hit) break;
                if (tail_window.size() > max_stop_len * 2 + 64) {
                    tail_window.erase(0, tail_window.size() - (max_stop_len + 32));
                }
            }
            if (on_token) {
                on_token(reinterpret_cast<const uint8_t *>(piece.data()), piece.size(), user_data);
            }
        }

        llama_batch_ext_clear(batch);
        const int32_t idx = llama_batch_ext_add_token(batch, 0, next_token);
        if (idx < 0) break;
        const llama_pos pos = n_cur;
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) break;
        if (!use_media) handle->cached_tokens.push_back(next_token);
        n_cur++;
    }

    const auto t_end = std::chrono::steady_clock::now();
    const int64_t total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_end - t_start).count();

    llama_sampler_free(smpl);
    llama_batch_ext_free(batch);

    if (on_complete) {
        on_complete(total_prompt, n_generated, ttft_ms, total_ms, user_data);
    }
    return 0;
}

}  // extern "C"
