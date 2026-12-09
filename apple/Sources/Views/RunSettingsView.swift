import SwiftUI

struct RunSettingsView: View {
    @ObservedObject var viewModel: StudioViewModel
    let onDismiss: (() -> Void)?

    var body: some View {
        if let session = viewModel.activeSession {
            let settingsBinding = Binding<RunSettings>(
                get: { viewModel.activeSession?.settings ?? RunSettings() },
                set: { viewModel.updateRunSettings($0) }
            )

            Form {
                if case let .ready(model, info) = viewModel.engineState {
                    Section("Loaded Model") {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(model.name).font(.headline)
                            Text("\(info.description.isEmpty ? "GGUF" : info.description) • \(formatByteCount(info.sizeBytes))")
                                .font(.caption.monospaced())
                                .foregroundStyle(.secondary)
                            Text("llama.cpp \(info.llamaVersion) • Metal GPU: \(session.settings.gpuLayers < 0 ? "All Layers" : "\(session.settings.gpuLayers)")")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.mint)
                        }
                    }
                }

                Section("Sampling") {
                    SliderRow(title: "Temperature", valueText: String(format: "%.2f", settingsBinding.wrappedValue.temperature), value: settingsBinding.temperature, range: 0...2, step: 0.05)
                    SliderRow(title: "Top-P", valueText: String(format: "%.2f", settingsBinding.wrappedValue.topP), value: settingsBinding.topP, range: 0.05...1.0, step: 0.05)
                    Stepper("Top-K: \(settingsBinding.wrappedValue.topK == 0 ? "Off" : "\(settingsBinding.wrappedValue.topK)")", value: settingsBinding.topK, in: 0...100, step: 5)
                    SliderRow(title: "Repeat Penalty", valueText: String(format: "%.2f", settingsBinding.wrappedValue.repeatPenalty), value: settingsBinding.repeatPenalty, range: 1.0...1.5, step: 0.05)
                    Stepper("Max Tokens: \(settingsBinding.wrappedValue.maxTokens)", value: settingsBinding.maxTokens, in: 128...4096, step: 128)
                }

                Section("Structured Output (GBNF Grammar)") {
                    Picker("Mode", selection: settingsBinding.structuredOutputMode) {
                        ForEach(StructuredOutputMode.allCases) { mode in
                            Text(mode.rawValue).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)

                    if settingsBinding.wrappedValue.structuredOutputMode == .customGbnf {
                        HStack {
                            Button("JSON") {
                                var s = settingsBinding.wrappedValue
                                s.customGrammar = BuiltInGrammars.jsonObjectGbnf
                                settingsBinding.wrappedValue = s
                            }.buttonStyle(.bordered).controlSize(.small)
                            Button("Key: Value") {
                                var s = settingsBinding.wrappedValue
                                s.customGrammar = BuiltInGrammars.keyValueListGbnf
                                settingsBinding.wrappedValue = s
                            }.buttonStyle(.bordered).controlSize(.small)
                            Button("Yes/No") {
                                var s = settingsBinding.wrappedValue
                                s.customGrammar = BuiltInGrammars.yesNoGbnf
                                settingsBinding.wrappedValue = s
                            }.buttonStyle(.bordered).controlSize(.small)
                        }
                        TextEditor(text: settingsBinding.customGrammar)
                            .font(.caption.monospaced())
                            .frame(minHeight: 90)
                    }
                }

                Section("Hardware (Reloads Model)") {
                    Picker("Context Window", selection: settingsBinding.contextLength) {
                        Text("2K").tag(2048)
                        Text("4K").tag(4096)
                        Text("8K").tag(8192)
                        Text("16K").tag(16384)
                    }
                    .pickerStyle(.segmented)

                    Picker("Apple Metal GPU", selection: settingsBinding.gpuLayers) {
                        Text("All Layers (Metal)").tag(-1)
                        Text("CPU Only").tag(0)
                    }
                    .pickerStyle(.segmented)

                    Stepper("CPU Threads: \(settingsBinding.wrappedValue.threads)", value: settingsBinding.threads, in: 1...max(2, viewModel.deviceSpecs.cpuCores))
                }

                Section {
                    Button("Reset Defaults", role: .destructive) {
                        viewModel.resetRunSettings()
                    }
                }
            }
            .navigationTitle("Run Settings")
            .toolbar {
                if let onDismiss {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done", action: onDismiss)
                    }
                }
            }
        }
    }
}

private struct SliderRow: View {
    let title: String
    let valueText: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title)
                Spacer()
                Text(valueText).font(.caption.monospaced()).foregroundStyle(.blue)
            }
            Slider(value: $value, in: range, step: step)
        }
    }
}
