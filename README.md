# Local AI Studio

A **Google AI Studio–inspired** multi-platform local LLM workbench for **Android, iPhone, iPad, macOS, and Windows**, powered by **`llama.cpp` (`v1.1.1`)** and quantized **GGUF** models running 100% offline on your own hardware.

## Platforms & Architecture

| Platform | Folder | Tech Stack | GPU / Acceleration |
| :--- | :--- | :--- | :--- |
| **Android** | [`android/`](android/) | Kotlin + Jetpack Compose (Material 3) + JNI | ARM64 NEON / dotprod |
| **iPhone & iPad** | [`apple/`](apple/) | Native SwiftUI (TabView on iPhone, 3-pane SplitView on iPad) + C++ Bridge | **Apple Metal GPU** |
| **macOS (Native)** | [`apple/`](apple/) | Universal SwiftUI (`NavigationSplitView` + Inspector) | **Apple Metal GPU** |
| **Windows & macOS Desktop** | [`desktop/`](desktop/) | Kotlin + Compose Multiplatform Desktop (3-pane Workbench) + JNI | **Metal GPU (macOS)** / CPU (Windows) |

Android and desktop share one Kotlin module, [`shared/agents`](shared/agents/), included by both Gradle builds as a composite build. It holds the Hayula Agents client, OpenAI tool-call handling, LAN/host safety checks and the streaming event types, so a fix there lands on both platforms at once.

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
- **Vision Models (image input)**: Chat about images with multimodal GGUF models (SmolVLM, Qwen2.5-VL, Gemma 3, LLaVA, ...) through llama.cpp's `mtmd` library. See [Vision models](#vision-models) below.
- **Prompt Library & Export**: Persistent local sessions + 1-click export as Markdown or JSON.

### Vision models

A vision model is two GGUF files: the language model and a vision projector (`mmproj-*.gguf`) from the same repo.

1. In **Models**, download the model, then download the repo's `mmproj` file (labeled *Vision projector*). The projector links itself to the models from that repo. For a model you imported yourself, use the image button on its row to pick the projector file.
2. Load (or reload) the model. Its row shows a **Vision** badge.
3. In the Workbench, use the image button next to the prompt box to attach up to 8 images (PNG, JPEG, BMP or GIF), then send. A message can be images only.

Images are copied into app storage and kept with the session. They work only with the Local backend; turns with images skip KV-cache prefix reuse. The projector runs on the GPU on desktop (when GPU layers are on) and Apple, and on the CPU on Android.

## Agent Network: UTA v7.1 + Hayula Agents

Every platform has an **Agents Hub** (Desktop: *Agents Hub* button, Android: *Agents* tab, Apple: *Agents Hub* in the sidebar) that makes Local AI Studio the shared local LLM for a network of agents:

| Node | Role | Default port |
|---|---|---|
| Local AI Studio provider server | OpenAI-compatible `/v1/models`, `/v1/chat/completions` (SSE, `response_format: json_object`, `tools` → `tool_calls`) | `8080` (also `1234`, `3456` presets) |
| [UTA](https://github.com/yahyasaqban-lab/uta) agent daemon | Coding agent (`uta api` / `uta web`); the app can link it, set tool permissions and chat with it from the Workbench | `8765` |
| [Hayula Agents](https://github.com/yahyasaqban-lab/hayula-agents) dashboard | Autonomous Arabic-first agent (`hayula dashboard`); the app can link its provider, chat with it from the Workbench, start/cancel runs, stream events and approve or deny tool calls | `5050` |

```bash
# UTA auto-discovers :8080 / :1234 / :3456, or point it explicitly:
uta --base-url http://localhost:8080/v1 --model "<loaded model>"

# Hayula: "Link Hayula" writes only model.provider/base_url/model in ~/hayula-agents/config.yaml
hayula dashboard                     # paste the printed http://127.0.0.1:5050/#token=... URL into the app
hayula dashboard --host 192.168.1.25 # from a phone/tablet: use your computer's LAN IP, not 0.0.0.0
```

### Chatting with Hayula from the Workbench

Pick **Hayula** as the Workbench backend (or press *Chat* in the Agents Hub). Each message you send starts a Hayula run; its model responses stream into the conversation and tool calls appear inline. When Hayula needs permission for an action (a shell command, a file write), an **Approve / Deny** banner appears above the conversation and in the Agents Hub. Stop cancels the run.

- Paste the full startup URL, including `#token=...`, into the URL field; the app splits out the token.
- Hayula validates the `Host` header, so `--host 0.0.0.0` is rejected by the dashboard. Start it with the LAN IP you'll connect to.
- Linking to a Hayula host that isn't `localhost` turns on LAN serving for the provider server automatically, so Hayula can reach the model loaded in the app.

Security defaults: the provider server binds to `127.0.0.1`; LAN (`0.0.0.0`) is opt-in with an optional bearer token. Cleartext `http://` clients are limited to localhost / private LAN addresses. Tokens (Hugging Face, Hayula, provider bearer) are never logged and are stored only in the OS secure store: the Keychain on iPhone/iPad/macOS, an Android Keystore–encrypted file on Android, and the macOS Keychain / Windows Credential Manager / Linux Secret Service on desktop. Without a keyring (e.g. headless Linux) desktop keeps them for the session only. Agent URLs, the provider port and the LAN toggle are remembered between launches. Older plaintext Hugging Face token files are migrated and deleted on first launch. GGUF models have no native function calling, so `tools` are described in the system prompt and `<tool_call>{...}</tool_call>` output is converted to OpenAI `tool_calls` (non-streaming requests).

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

> **macOS first launch:** Because the prebuilt `.dmg` is not notarized with a paid Apple Developer certificate, macOS may show *"Apple could not verify Local AI Studio.app"*. Clear the quarantine flag once in Terminal:
> ```bash
> xattr -cr "/Applications/Local AI Studio.app"
> ```
> Or go to **System Settings → Privacy & Security → Open Anyway**.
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
Requires Xcode 16+ and [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`). On a fresh Mac, finish Xcode's one-time setup first, or CMake can't find a compiler:
```bash
sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
sudo xcodebuild -runFirstLaunch
```
```bash
# 1. Build universal Apple llama.xcframework with Metal GPU
cd third_party/llama.cpp
./build-xcframework.sh ios-device ios-sim macos

# 2. Generate Xcode project and open in Xcode
cd ../../apple
xcodegen generate
open LocalAIStudio.xcodeproj
```

### Running the tests
```bash
cd android && ./gradlew :agents:test testDebugUnitTest   # shared module + Android unit tests
cd desktop && ./gradlew test                             # desktop unit tests
KEYRING_IT=1 ./gradlew test                              # also round-trips a value through the real OS keyring

cd apple && xcodegen generate && \
  xcodebuild -project LocalAIStudio.xcodeproj -scheme LocalAIStudio -destination 'platform=macOS' CODE_SIGNING_ALLOWED=NO test
```
The Hayula client is tested against a fake dashboard (OkHttp `MockWebServer` in Kotlin, a `URLProtocol` stub in Swift), so no running Hayula is needed.

## Automated Cloud Builds (GitHub Actions)

Every push to `main` runs [`.github/workflows/build-all.yml`](.github/workflows/build-all.yml), automatically building and uploading:
- **Android**: `LocalAIStudio-Android-APK` (`app-debug.apk`)
- **macOS**: `LocalAIStudio-macOS-DMG` (`.dmg` with embedded Metal shaders)
- **Windows**: `LocalAIStudio-Windows-MSI` (`.msi` installer)
- **Apple SwiftUI**: Runs the XCTest suite on macOS and verifies both **iPhone/iPad (iOS Simulator)** and **macOS** builds via `xcodebuild`.
- **Tests**: Shared module, Android, desktop (macOS + Windows) and Apple unit tests run on every push.
