#ifndef LLAMA_BRIDGE_H
#define LLAMA_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef void (*las_token_cb)(const uint8_t * bytes, size_t len, void * user_data);
typedef void (*las_complete_cb)(int32_t prompt_tokens, int32_t generated_tokens, int64_t ttft_ms, int64_t total_ms, void * user_data);
typedef void (*las_error_cb)(const char * message, void * user_data);

void * las_load_model(
    const char * model_path,
    int32_t n_ctx,
    int32_t n_threads,
    int32_t n_batch,
    int32_t n_gpu_layers
);

void las_unload_model(void * handle);
void las_clear_kv_cache(void * handle);
void las_cancel_generation(void * handle);

// Caller must free returned string with las_free_string
char * las_get_model_info_json(void * handle);
void las_free_string(char * str);

// Loads a vision projector (mmproj GGUF) for the loaded model.
// Returns true when the projector loaded and supports image input.
bool las_load_projector(void * handle, const char * mmproj_path, int32_t n_threads, bool use_gpu);

// Marker that stands for one image inside message text (static string, do not free).
const char * las_media_marker(void);

int32_t las_generate_chat(
    void * handle,
    const char * const * roles,
    const char * const * contents,
    int32_t n_messages,
    const uint8_t * const * image_data,   // encoded image files (PNG/JPEG/...), in marker order
    const size_t * image_sizes,
    int32_t n_images,
    const char * const * stop_sequences,
    int32_t n_stop_sequences,
    const char * grammar_gbnf,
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
);

#ifdef __cplusplus
}
#endif

#endif // LLAMA_BRIDGE_H
