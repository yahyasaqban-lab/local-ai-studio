# Local AI Studio

A **Google AI Studio–inspired** multi-platform local LLM workbench for **Android, iPhone, iPad, macOS, and Windows**, powered by **`llama.cpp` (`v1.1.1`)** and quantized **GGUF** models running 100% offline on your own hardware.

## Platforms & Architecture

| Platform | Folder | Tech Stack | GPU / Acceleration |
| :--- | :--- | :--- | :--- |
| **Android** | [`android/`](android/) | Kotlin + Jetpack Compose (Material 3) + JNI | ARM64 NEON / dotprod |
| **iPhone & iPad** | [`apple/`](apple/) | Native SwiftUI (TabView on iPhone, 3-pane SplitView on iPad) + C++ Bridge | **Apple Metal GPU** |
| **macOS (Native)** | [`apple/`](apple/) | Universal SwiftUI (`NavigationSplitView` + Inspector) | **Apple Metal GPU** |
| **Windows & macOS Desktop** | [`desktop/`](desktop/) | Kotlin + Compose Multiplatform Desktop (3-pane Workbench) + JNI | **Metal GPU (macOS)** / CPU (Windows) |

## Shared Core Features Across Every Platform

- **AI Studio Workbench**: Collapsible System Instructions with presets, multi-turn streaming chat, Markdown & fenced code block rendering, Stop button (aborts even during prompt prefill), Regenerate, and live telemetry (`tok/s`, TTFT ms, input/output token counts).
- **Multi-Turn KV-Cache Prefix Reuse**: Reuses unchanged prompt prefixes across turns via `llama_memory_seq_rm` (with automatic fallback for recurrent/hybrid models).
- **Structured Output (GBNF Grammar-Constrained Sampling)**: Built-in RFC-8259 **JSON Object** mode and **Custom GBNF** editor enforced directly inside `llama.cpp`.
- **Model Manager (Hugging Face + Local Import)**:
  - Curated starter GGUF models (Qwen 2.5, Llama 3.2, Gemma 3, SmolLM2)
  - Live Hugging Face Hub GGUF repository search & quantization picker
  - Resumable HTTPS downloads (`Range` resume + `GGUF` magic header validation + optional HF access token for gated repos)
  - Native local `.gguf` file import (Android SAF, iOS/iPadOS Files app, macOS/Windows file picker)
  - Real-time RAM fit indicator (`Fits RAM` / `Tight RAM` / `May OOM`)
- **Prompt Library & Export**: Persistent local sessions + 1-click export as Markdown or JSON.

## Agent Network: UTA v7.1 + Hayula Agents

Every platform has an **Agents Hub** (Desktop: *UTA* tab, Android: *UTA* tab, Apple: *Agents Hub*) that makes Local AI Studio the shared local LLM for a network of agents:

| Node | Role | Default port |
|---|---|---|
| Local AI Studio provider server | OpenAI-compatible `/v1/models`, `/v1/chat/completions` (SSE, `response_format: json_object`, `tools` → `tool_calls`) | `8080` (also `1234`, `3456` presets) |
| [UTA](https://github.com/yahyasaqban-lab/uta) agent daemon | Coding agent (`uta api` / `uta web`); the app can link it, set tool permissions and chat with it from the Workbench | `8765` |
| [Hayula Agents](https://github.com/yahyasaqban-lab/hayula-agents) dashboard | Autonomous Arabic-first agent (`hayula dashboard`); the app can link its provider, start/cancel runs and stream events | `5050` |

```bash
# UTA auto-discovers :8080 / :1234 / :3456, or point it explicitly:
uta --base-url http://localhost:8080/v1 --model "<loaded model>"

# Hayula: "Link Hayula" writes only model.provider/base_url/model in ~/hayula-agents/config.yaml
hayula dashboard            # paste the printed one-time token into the app
hayula dashboard --host 0.0.0.0   # needed to drive it from a phone/tablet over LAN
```

Security defaults: the provider server binds to `127.0.0.1`; LAN (`0.0.0.0`) is opt-in with an optional bearer token. Cleartext `http://` clients are limited to localhost / private LAN addresses. Tokens are kept in memory and never logged. GGUF models have no native function calling, so `tools` are described in the system prompt and `<tool_call>{...}</tool_call>` output is converted to OpenAI `tool_calls` (non-streaming requests).

## Building Locally


First, clone `llama.cpp v1.1.1` once at the repository root (shared by all platforms):

```bash
git clone --depth 1 --branch v1.1.1 https://github.com/ggml-org/llama.cpp.git third_party/llama.cpp
```

### Android
```bash
cd android
./gradlew testDebugUnitTest assembleDebug
# Output: android/app/build/outputs/apk/debug/app-debug.apk
```

### macOS & Windows Desktop
```bash
# 1. Build native llama_studio library (Metal enabled automatically on macOS)
cmake -S desktop/native -B desktop/native/build -DCMAKE_BUILD_TYPE=Release
cmake --build desktop/native/build --config Release -j

# 2. Copy into resources & run or package
mkdir -p desktop/src/main/resources/native/macos
cp desktop/native/build/libllama_studio.dylib desktop/src/main/resources/native/macos/

cd desktop
./gradlew run           # Launch immediately
./gradlew packageDmg    # macOS installer (.dmg)
# On Windows: .\gradlew.bat packageMsi
```

### iPhone, iPad & macOS (Native SwiftUI)
Requires Xcode 16+ and [XcodeGen](https://github.com/yonaskolb/XcodeGen):
```bash
# 1. Build universal Apple llama.xcframework with Metal GPU
cd third_party/llama.cpp
./build-xcframework.sh ios-device ios-sim macos

# 2. Generate Xcode project and open in Xcode
cd ../../apple
xcodegen generate
open LocalAIStudio.xcodeproj
```

## Automated Cloud Builds (GitHub Actions)

Every push to `main` runs [`.github/workflows/build-all.yml`](.github/workflows/build-all.yml), automatically building and uploading:
- **Android**: `LocalAIStudio-Android-APK` (`app-debug.apk`)
- **macOS**: `LocalAIStudio-macOS-DMG` (`.dmg` with embedded Metal shaders)
- **Windows**: `LocalAIStudio-Windows-MSI` (`.msi` installer)
- **Apple SwiftUI**: Verifies both **iPhone/iPad (iOS Simulator)** and **macOS** builds via `xcodebuild`.
