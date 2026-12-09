import SwiftUI
import UniformTypeIdentifiers

struct ModelsLibraryView: View {
    @ObservedObject var viewModel: StudioViewModel

    @State private var selectedSegment = 0
    @State private var showFileImporter = false
    @State private var showTokenSheet = false
    @State private var tokenDraft = ""

    var body: some View {
        VStack(spacing: 0) {
            // Device telemetry + Quick import bar
            VStack(spacing: 8) {
                HStack {
                    Text("RAM: \(formatByteCount(Int64(viewModel.deviceSpecs.totalRamBytes))) • \(viewModel.deviceSpecs.cpuCores) cores")
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                HStack(spacing: 8) {
                    Button {
                        showFileImporter = true
                    } label: {
                        Label("Import Local .gguf", systemImage: "folder.badge.plus")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)

                    Button {
                        tokenDraft = viewModel.hfToken
                        showTokenSheet = true
                    } label: {
                        Label(viewModel.hfToken.isEmpty ? "HF Token" : "Token Set", systemImage: "key")
                    }
                    .buttonStyle(.bordered)
                }

                if !viewModel.activeDownloads.isEmpty {
                    ForEach(Array(viewModel.activeDownloads.values)) { item in
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(item.displayName).font(.caption.bold()).lineLimit(1)
                                Spacer()
                                Button {
                                    viewModel.cancelDownload(item.id)
                                } label: {
                                    Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                                }
                                .buttonStyle(.plain)
                            }
                            ProgressView(value: item.fraction)
                            Text("\(formatByteCount(item.bytesDownloaded)) / \(formatByteCount(item.totalBytes))")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                        }
                        .padding(8)
                        .background(Color.secondary.opacity(0.12))
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                }

                Picker("Section", selection: $selectedSegment) {
                    Text("Installed (\(viewModel.installedModels.count))").tag(0)
                    Text("Featured").tag(1)
                    Text("Hugging Face").tag(2)
                }
                .pickerStyle(.segmented)
            }
            .padding(12)

            Divider()

            switch selectedSegment {
            case 0:
                installedList
            case 1:
                featuredList
            default:
                huggingFaceSearch
            }
        }
        .navigationTitle("Models")
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [UTType.data, UTType.item],
            allowsMultipleSelection: false
        ) { result in
            if case let .success(urls) = result, let picked = urls.first {
                viewModel.importLocalFile(picked)
            }
        }
        .sheet(isPresented: $showTokenSheet) {
            NavigationStack {
                Form {
                    Section(footer: Text("Optional. Needed only for gated Hugging Face repos (e.g. Meta Llama / Google Gemma).")) {
                        SecureField("hf_...", text: $tokenDraft)
                    }
                }
                .navigationTitle("HF Access Token")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { showTokenSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            viewModel.saveHfToken(tokenDraft)
                            showTokenSheet = false
                        }
                    }
                }
            }
            .presentationDetents([.medium])
        }
    }

    private var installedList: some View {
        List {
            if viewModel.installedModels.isEmpty {
                ContentUnavailableView(
                    "No Local GGUF Models",
                    systemImage: "cpu",
                    description: Text("Import a .gguf file or download one from Featured / Hugging Face.")
                )
            } else {
                ForEach(viewModel.installedModels) { model in
                    let isLoaded: Bool = {
                        if case let .ready(m, _) = viewModel.engineState, m.id == model.id { return true }
                        if case let .generating(m, _) = viewModel.engineState, m.id == model.id { return true }
                        return false
                    }()
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(model.name).font(.headline)
                                Text("\(formatByteCount(model.sizeBytes)) • \(model.quantization ?? "GGUF")")
                                    .font(.caption.monospaced())
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            RamFitBadge(fit: viewModel.deviceSpecs.estimateFit(modelBytes: model.sizeBytes))
                        }
                        HStack {
                            if isLoaded {
                                Button("Unload") { viewModel.unloadModel() }
                                    .buttonStyle(.bordered)
                            } else {
                                Button("Load into Workbench") { viewModel.loadModel(model) }
                                    .buttonStyle(.borderedProminent)
                            }
                            Spacer()
                            Button(role: .destructive) {
                                viewModel.deleteModel(model)
                            } label: {
                                Image(systemName: "trash")
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                    .padding(.vertical, 4)
                }
            }
        }
    }

    private var featuredList: some View {
        List(viewModel.curatedModels) { item in
            let installed = viewModel.installedModels.contains { $0.fileName == item.fileName }
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(item.displayName).font(.headline)
                    Spacer()
                    RamFitBadge(fit: viewModel.deviceSpecs.estimateFit(modelBytes: item.approxSizeBytes))
                }
                Text(item.summary).font(.subheadline).foregroundStyle(.secondary)
                Text("\(item.repoId) • \(item.approxSizeLabel) • \(item.quantization)")
                    .font(.caption2.monospaced())
                    .foregroundStyle(.blue)
                Button {
                    viewModel.downloadCurated(item)
                } label: {
                    Label(installed ? "Installed" : "Download GGUF", systemImage: "arrow.down.circle")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(installed)
            }
            .padding(.vertical, 4)
        }
    }

    private var huggingFaceSearch: some View {
        VStack(spacing: 0) {
            if let repo = viewModel.selectedRepo {
                HStack {
                    Button {
                        viewModel.selectedRepo = nil
                        viewModel.selectedRepoFiles = []
                    } label: {
                        Label("Back", systemImage: "chevron.left")
                    }
                    Text(repo.repoId).font(.headline).lineLimit(1)
                    Spacer()
                }
                .padding(12)
                Divider()

                if viewModel.isLoadingRepoFiles {
                    ProgressView("Loading .gguf files...").padding(24)
                    Spacer()
                } else {
                    List(viewModel.selectedRepoFiles) { file in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(file.fileName).font(.subheadline.bold())
                                HStack(spacing: 6) {
                                    Text(formatByteCount(file.sizeBytes)).font(.caption.monospaced()).foregroundStyle(.secondary)
                                    if let q = file.quantization {
                                        Text(q).font(.caption.monospaced()).foregroundStyle(.blue)
                                    }
                                    RamFitBadge(fit: viewModel.deviceSpecs.estimateFit(modelBytes: file.sizeBytes))
                                }
                            }
                            Spacer()
                            Button {
                                viewModel.downloadHfFile(file)
                            } label: {
                                Image(systemName: "arrow.down.circle.fill").font(.title3)
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                }
            } else {
                HStack {
                    TextField("Search Hugging Face GGUF (qwen, gemma, llama)...", text: $viewModel.hfSearchQuery)
                        .textFieldStyle(.roundedBorder)
                        .onSubmit { viewModel.searchHuggingFace() }
                    Button("Search") { viewModel.searchHuggingFace() }
                        .buttonStyle(.borderedProminent)
                        .disabled(viewModel.isSearchingHf)
                }
                .padding(12)

                if viewModel.isSearchingHf {
                    ProgressView().padding()
                }

                List(viewModel.hfSearchResults) { repo in
                    Button {
                        viewModel.inspectRepo(repo)
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(repo.repoId).font(.subheadline.bold()).foregroundStyle(.blue)
                            Text("Downloads: \(repo.downloads) • Likes: \(repo.likes)")
                                .font(.caption.monospaced())
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
    }
}

private struct RamFitBadge: View {
    let fit: RamFit

    var body: some View {
        let (label, color): (String, Color) = {
            switch fit {
            case .comfortable: return ("Fits RAM", .mint)
            case .tight: return ("Tight RAM", .orange)
            case .tooLarge: return ("May OOM", .red)
            }
        }()
        Text(label)
            .font(.caption2.monospaced())
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.16))
            .clipShape(RoundedRectangle(cornerRadius: 5))
    }
}
