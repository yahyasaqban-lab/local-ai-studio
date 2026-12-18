import SwiftUI
import UniformTypeIdentifiers
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

func copyToClipboard(_ text: String) {
    #if canImport(UIKit)
    UIPasteboard.general.string = text
    #elseif canImport(AppKit)
    NSPasteboard.general.clearContents()
    NSPasteboard.general.setString(text, forType: .string)
    #endif
}

struct WorkbenchView: View {
    @ObservedObject var viewModel: StudioViewModel
    let onOpenModels: () -> Void
    let onToggleSettings: () -> Void

    @State private var composerText = ""
    @State private var showImagePicker = false
    @State private var systemExpanded = false

    private let systemPresets: [(String, String)] = [
        ("Assistant", "You are a helpful, concise AI assistant running locally on Apple Silicon."),
        ("Code Expert", "You are a senior software engineer. Provide clean, idiomatic code with brief explanations."),
        ("JSON Strict", "Return ONLY valid JSON matching the requested schema."),
        ("Tutor", "Explain concepts step by step with concise examples.")
    ]

    var body: some View {
        let session = viewModel.activeSession
        let isUta = viewModel.workbenchBackend == .utaAgent
        let isHayula = viewModel.workbenchBackend == .hayulaAgent
        let isAgent = isUta || isHayula
        let isReady: Bool = {
            if isAgent { return true }
            if case .ready = viewModel.engineState { return true }
            return false
        }()
        let isGenerating: Bool = {
            if isAgent { return viewModel.isUtaStreaming }
            if case .generating = viewModel.engineState { return true }
            return false
        }()

        VStack(spacing: 0) {
            // Collapsible System Instructions
            if let session {
                DisclosureGroup(isExpanded: $systemExpanded) {
                    VStack(alignment: .leading, spacing: 8) {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(systemPresets, id: \.0) { preset in
                                    Button(preset.0) {
                                        viewModel.updateSystemInstruction(preset.1)
                                    }
                                    .buttonStyle(.bordered)
                                    .controlSize(.small)
                                }
                            }
                        }
                        TextEditor(text: Binding(
                            get: { session.systemInstruction },
                            set: { viewModel.updateSystemInstruction($0) }
                        ))
                        .frame(minHeight: 56, maxHeight: 110)
                        .font(.subheadline)
                        .padding(6)
                        .background(Color.secondary.opacity(0.12))
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    .padding(.top, 6)
                } label: {
                    HStack {
                        Text("SYSTEM INSTRUCTIONS")
                            .font(.caption.monospaced().bold())
                            .foregroundStyle(.blue)
                        if !systemExpanded {
                            Text(session.systemInstruction)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(.ultraThinMaterial)

                // Quick parameters + Model Switcher bar
                HStack(spacing: 8) {
                    Picker("Backend", selection: Binding(
                        get: { viewModel.workbenchBackend },
                        set: { viewModel.setWorkbenchBackend($0) }
                    )) {
                        ForEach(AppleWorkbenchBackend.allCases) { b in Text(b.rawValue).tag(b) }
                    }
                    .pickerStyle(.menu)
                    .labelsHidden()
                    .fixedSize()
                    Menu {
                        if viewModel.installedModels.isEmpty {
                            Button("No models installed — Open Models") { onOpenModels() }
                        } else {
                            ForEach(viewModel.arrangedInstalledModels) { model in
                                let compat = viewModel.compatibility(for: model.sizeBytes)
                                Button {
                                    viewModel.loadModel(model)
                                } label: {
                                    Text("\(model.isPinned ? "★ " : "")\(model.name) • \(compat.availability.rawValue)")
                                }
                            }
                            Divider()
                            if case .ready = viewModel.engineState {
                                Button("Unload Model", role: .destructive) { viewModel.unloadModel() }
                            }
                            Button("Manage & Arrange Models...") { onOpenModels() }
                        }
                    } label: {
                        let activeTitle: String = {
                            switch viewModel.engineState {
                            case let .ready(m, _), let .generating(m, _): return m.name
                            case let .loading(m): return "Loading \(m.name)..."
                            default: return "Select Model"
                            }
                        }()
                        Label(activeTitle, systemImage: "cpu")
                            .font(.caption.bold())
                            .lineLimit(1)
                    }

                    ParamChip(text: String(format: "T=%.2f", session.settings.temperature))
                    ParamChip(text: "CTX=\(session.settings.contextLength / 1024)K")
                    if session.settings.structuredOutputMode != .none {
                        ParamChip(text: session.settings.structuredOutputMode.rawValue)
                    }
                    Spacer()
                    Menu {
                        Button("Copy as Markdown") {
                            copyToClipboard(session.exportMarkdown())
                            viewModel.showNotice("Copied prompt as Markdown")
                        }
                        Button("Copy as JSON") {
                            copyToClipboard(session.exportJson())
                            viewModel.showNotice("Copied prompt as JSON")
                        }
                        Divider()
                        Button("Clear Conversation", role: .destructive) {
                            viewModel.clearActiveSession()
                        }
                    } label: {
                        Label("Export", systemImage: "chevron.left.forwardslash.chevron.right")
                            .font(.caption)
                    }
                    Button(action: onToggleSettings) {
                        Label("Settings", systemImage: "slider.horizontal.3")
                            .font(.caption)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                Divider()
            }

            // Inline Hayula tool-approval banner
            if let req = viewModel.hayulaPendingApproval {
                HayulaApprovalBanner(request: req) { viewModel.answerHayulaApproval($0) }
                Divider()
            }

            // Messages or empty state
            if let session, !session.messages.isEmpty || isGenerating {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 12) {
                            ForEach(session.messages) { msg in
                                let isLastModel = msg.role == .assistant && msg.id == session.messages.last?.id
                                TurnBubbleView(
                                    message: msg,
                                    canRegenerate: isLastModel && !isGenerating,
                                    onCopy: {
                                        copyToClipboard(msg.content)
                                        viewModel.showNotice("Copied to clipboard")
                                    },
                                    onRegenerate: { viewModel.regenerateLastResponse() }
                                )
                                .id(msg.id)
                            }

                            if isGenerating {
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack(spacing: 8) {
                                        ProgressView().controlSize(.small)
                                        Text(viewModel.streamingBuffer.isEmpty ? "MODEL • PREFILLING..." : "MODEL • GENERATING...")
                                            .font(.caption.monospaced().bold())
                                            .foregroundStyle(.mint)
                                    }
                                    if !viewModel.streamingBuffer.isEmpty {
                                        Text(LocalizedStringKey(viewModel.streamingBuffer))
                                            .font(.body)
                                            .textSelection(.enabled)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(12)
                                .background(Color.secondary.opacity(0.08))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 12)
                                        .stroke(Color.blue.opacity(0.5), lineWidth: 1)
                                )
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                                .id("streaming-turn")
                            }
                        }
                        .padding(14)
                    }
                    .onChange(of: viewModel.streamingBuffer) { _, _ in
                        withAnimation { proxy.scrollTo("streaming-turn", anchor: .bottom) }
                    }
                    .onChange(of: session.messages.count) { _, _ in
                        if let lastId = session.messages.last?.id {
                            withAnimation { proxy.scrollTo(lastId, anchor: .bottom) }
                        }
                    }
                }
            } else {
                VStack(spacing: 14) {
                    Spacer()
                    Image(systemName: "sparkles")
                        .font(.system(size: 40))
                        .foregroundStyle(.blue)
                    Text("Local AI Studio")
                        .font(.title2.bold())
                    Text(isHayula
                         ? "Chatting with Hayula Agents at \(viewModel.hayulaUrl). Each message runs as a Hayula task; tool calls that need approval show a banner above."
                         : isUta
                         ? "Chatting with the UTA agent at \(viewModel.utaDaemonUrl)."
                         : isReady
                         ? "Model loaded with Apple Metal GPU. Enter a prompt below to run completely offline."
                         : "Download a GGUF model from Hugging Face or import a local .gguf file to get started.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 420)
                    if !isReady {
                        Button(action: onOpenModels) {
                            Label("Open Model Library", systemImage: "cpu")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    Spacer()
                }
                .padding(24)
            }

            Divider()

            if !viewModel.pendingImages.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(viewModel.pendingImages, id: \.self) { path in
                            AttachmentThumbView(path: path, size: 56) {
                                viewModel.removePendingImage(path)
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 10)
                }
            }

            // Composer bar
            HStack(alignment: .bottom, spacing: 10) {
                if !isUta && !isHayula {
                    Button {
                        showImagePicker = true
                    } label: {
                        Image(systemName: "photo")
                            .frame(width: 22, height: 22)
                    }
                    .buttonStyle(.bordered)
                    .disabled(isGenerating)
                    .help("Attach images (vision models)")
                    .fileImporter(
                        isPresented: $showImagePicker,
                        allowedContentTypes: [.png, .jpeg, .bmp, .gif],
                        allowsMultipleSelection: true
                    ) { result in
                        if case let .success(urls) = result { viewModel.attachImages(urls) }
                    }
                }
                TextField(
                    isHayula ? "Assign a task to Hayula (Arabic/English)..."
                        : isUta ? "Send a task to the UTA agent..."
                        : isReady ? "Type a prompt to run locally..." : "Load a local GGUF model first...",
                    text: $composerText,
                    axis: .vertical
                )
                .lineLimit(1...6)
                .textFieldStyle(.roundedBorder)
                .onSubmit {
                    if isReady && !isGenerating && (!composerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !viewModel.pendingImages.isEmpty) {
                        let prompt = composerText
                        composerText = ""
                        viewModel.sendUserMessage(prompt)
                    }
                }

                if isGenerating {
                    Button(role: .destructive) {
                        viewModel.stopGeneration()
                    } label: {
                        Image(systemName: "stop.fill")
                            .frame(width: 22, height: 22)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.red)
                } else {
                    Button {
                        let prompt = composerText
                        composerText = ""
                        viewModel.sendUserMessage(prompt)
                    } label: {
                        Image(systemName: "arrow.up")
                            .frame(width: 22, height: 22)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(!isReady || (composerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && viewModel.pendingImages.isEmpty))
                }
            }
            .padding(12)
            .background(.ultraThinMaterial)
        }
    }
}

struct HayulaApprovalBanner: View {
    let request: HayulaApprovalRequest
    let onAnswer: (Bool) -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 10) {
            Image(systemName: "exclamationmark.shield")
                .foregroundStyle(.orange)
            VStack(alignment: .leading, spacing: 2) {
                Text("Approval needed (\(request.kind.isEmpty ? "tool" : request.kind))")
                    .font(.caption.bold())
                Text(request.detail)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(3)
                    .textSelection(.enabled)
            }
            Spacer()
            Button("Deny") { onAnswer(false) }
                .buttonStyle(.bordered)
                .controlSize(.small)
            Button("Approve") { onAnswer(true) }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(Color.orange.opacity(0.14))
    }
}

private struct ParamChip: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.caption2.monospaced())
            .foregroundStyle(.secondary)
            .padding(.horizontal, 6)
            .padding(.vertical, 3)
            .background(Color.secondary.opacity(0.15))
            .clipShape(RoundedRectangle(cornerRadius: 6))
    }
}

private struct TurnBubbleView: View {
    let message: ChatMessage
    let canRegenerate: Bool
    let onCopy: () -> Void
    let onRegenerate: () -> Void

    var body: some View {
        let isUser = message.role == .user
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(isUser ? "USER" : "MODEL")
                    .font(.caption.monospaced().bold())
                    .foregroundStyle(isUser ? .blue : .mint)
                Spacer()
                if canRegenerate {
                    Button(action: onRegenerate) {
                        Image(systemName: "arrow.clockwise")
                            .font(.caption)
                    }
                    .buttonStyle(.plain)
                }
                Button(action: onCopy) {
                    Image(systemName: "doc.on.doc")
                        .font(.caption)
                }
                .buttonStyle(.plain)
            }

            if !message.imagePaths.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(message.imagePaths, id: \.self) { AttachmentThumbView(path: $0, size: 120) }
                    }
                }
            }

            if isUser {
                Text(message.content)
                    .font(.body)
                    .textSelection(.enabled)
            } else {
                Text(LocalizedStringKey(message.content))
                    .font(.body)
                    .textSelection(.enabled)
            }

            if let m = message.metrics {
                Text(String(format: "%.1f tok/s • TTFT %lldms • %d in / %d out tok", m.tokensPerSecond, m.ttftMs, m.promptTokens, m.generatedTokens))
                    .font(.caption2.monospaced())
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(isUser ? Color.secondary.opacity(0.16) : Color.secondary.opacity(0.08))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}

/// Thumbnail of an attached image; shows a placeholder when the file can't be read.
struct AttachmentThumbView: View {
    let path: String
    let size: CGFloat
    var onRemove: (() -> Void)? = nil

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Group {
                #if canImport(UIKit)
                if let img = UIImage(contentsOfFile: path) {
                    Image(uiImage: img).resizable().scaledToFill()
                } else {
                    Image(systemName: "photo.badge.exclamationmark").foregroundStyle(.secondary)
                }
                #else
                if let img = NSImage(contentsOfFile: path) {
                    Image(nsImage: img).resizable().scaledToFill()
                } else {
                    Image(systemName: "photo.badge.exclamationmark").foregroundStyle(.secondary)
                }
                #endif
            }
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .overlay(RoundedRectangle(cornerRadius: 8).stroke(.secondary.opacity(0.3)))

            if let onRemove {
                Button(action: onRemove) {
                    Image(systemName: "xmark.circle.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, .black.opacity(0.6))
                }
                .buttonStyle(.plain)
                .padding(2)
                .accessibilityLabel("Remove image")
            }
        }
    }
}
