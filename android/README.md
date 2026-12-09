# Local AI Studio (Android)

An **AI Studio–inspired** native Android workbench for running quantized **GGUF** large language models completely on-device via **`llama.cpp` (`v1.1.1`)**.

## Features

- **AI Studio–style Workbench**
  - Collapsible **System Instructions** with quick presets (Assistant, Code Expert, JSON Strict, Tutor)
  - Multi-turn local chat with **KV-cache prefix reuse** (skips re-prefilling unchanged history on follow-up turns for dramatically faster replies)
  - Rich **Markdown & fenced code block rendering** with language labels and 1-tap code copy
  - Streaming token output, **Stop** button (aborts even during prompt prefill), **Edit & Re-run** from any turn, and **Regenerate**
  - Per-turn telemetry: **tokens/sec**, **TTFT (ms)**, prompt tokens, and generated tokens
  - Local **Prompt Library** drawer + **Export Prompt** (Copy as Markdown or JSON)
- **Run Settings & Structured Output**
  - Temperature, Top-P, Top-K, Min-P, Repeat Penalty, Max Output Tokens, Context Window (`2K` / `4K` / `8K` / `16K`), CPU Threads, Stop Sequences, and Reset Defaults
  - **Structured Output (GBNF Grammar-Constrained Sampling)**: toggle **JSON Object** mode (RFC-8259) or write/pick **Custom GBNF** grammars (`Key: Value`, `Yes/No`, etc.) enforced directly by `llama.cpp`
  - Displays live GGUF metadata from `llama.cpp` (architecture, size, train context, embedded chat template status)
- **Model Manager (Hugging Face + Local Import)**
  - **Featured** mobile-ready starter GGUF models (Qwen 2.5, SmolLM2, Llama 3.2, Gemma 3)
  - **Hugging Face Hub Search** to find any public GGUF repo, inspect quantizations & exact file sizes, and download with resumable HTTPS streaming
  - **Local `.gguf` File Import** via Android Storage Access Framework (`OpenDocument`) with `GGUF` magic-header validation
  - Optional Hugging Face access token for gated repositories
  - Live device RAM & free storage telemetry with per-model **Fits RAM / Tight RAM / May OOM** badges

## Build Options

### Option 1: Build with Android Studio (Local)
Install **Android Studio Ladybug (2024.2+)** (includes JDK 17, Android SDK 35, NDK, and CMake 3.22.1+):
1. Open `/Users/yahya/Documents/R/local-ai-studio-android` in Android Studio.
2. *(Optional faster/offline sync)* Pre-clone `llama.cpp`:
   ```bash
   git clone --depth 1 --branch v1.1.1 https://github.com/ggml-org/llama.cpp.git third_party/llama.cpp
   ```
3. Run the `app` target on a 64-bit Android device (`arm64-v8a`, Android 8.0+) or `x86_64` emulator.

### Option 2: Build APK Automatically in GitHub Actions (No Local Android SDK Needed)
Push `local-ai-studio-android/` to a GitHub repository. The included [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) workflow automatically runs unit tests, compiles `llama.cpp v1.1.1` with NDK + CMake, and uploads an installable **`LocalAIStudio-debug-apk`** artifact.

## Architecture Overview

- `app/src/main/cpp/llama_jni.cpp` — Native JNI bridge targeting `llama.cpp v1.1.1` (`llama_batch_ext_*`, `llama_process`, `llama_sampler_chain_*`, `llama_sampler_init_grammar`, `llama_memory_seq_rm` KV prefix reuse, `abort_callback`, raw UTF-8 byte streaming).
- `app/src/main/java/com/localaistudio/app/engine/` — `LlamaNative` JNI declarations & `LlamaEngine` single-thread coroutine dispatcher + incremental UTF-8 decoder.
- `app/src/main/java/com/localaistudio/app/data/` — `StudioRepository`, `HuggingFaceClient`, `BuiltInGrammars`, `SessionExporter`, and `DeviceInfoProvider`.
- `app/src/main/java/com/localaistudio/app/ui/` — Jetpack Compose Material 3 dark workbench, Markdown/code block renderer, Run Settings bottom sheet, and Model Manager.
- `app/src/test/java/com/localaistudio/app/StudioUnitTests.kt` — JVM unit tests for GGUF metadata parsing, RAM fit heuristics, GBNF grammar resolution, Markdown parser, and session export.
