import SwiftUI
import UniformTypeIdentifiers

struct ModelsLibraryView: View {
    @ObservedObject var viewModel: StudioViewModel

    @State private var selectedSegment = 0
    @State private var showFileImporter = false
    /// When set, the file importer is picking a vision projector for this model instead of importing a model.
    @State private var projectorTarget: LocalModel?
    @State private var showTokenSheet = false
    @State private var tokenDraft = ""
    @State private var renamingModel: LocalModel?
    @State private var renameDraft = ""

    private let ramProfiles: [(String, Int?)] = [
        ("This Device", nil),
        ("4 GB", 4),
        ("6 GB", 6),
        ("8 GB", 8),
        ("16 GB", 16),
        ("32 GB", 32)
    ]

    var body: some View {
        VStack(spacing: 0) {
            // Device telemetry, RAM profile, Sort/Filter & Quick Import bar
            VStack(spacing: 8) {
                HStack {
                    Text("RAM: \(formatByteCount(Int64(viewModel.deviceSpecs.totalRamBytes))) • \(viewModel.deviceSpecs.cpuCores) cores")
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                    Spacer()
                    Toggle("Runnable Only", isOn: $viewModel.runnableOnly)
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                        .fixedSize()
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

                HStack(spacing: 8) {
                    Menu {
                        ForEach(ramProfiles, id: \.0) { label, gb in
                            Button(label) { viewModel.ramProfileOverrideGb = gb }
                        }
                    } label: {
                        let currentLabel = ramProfiles.first { $0.1 == viewModel.ramProfileOverrideGb }?.0 ?? "This Device"
                        Label("RAM: \(currentLabel)", systemImage: "memorychip")
                            .font(.caption)
                    }
                    .buttonStyle(.bordered)

                    Menu {
                        ForEach(ModelSortOrder.allCases) { order in
                            Button(order.rawValue) { viewModel.modelSortOrder = order }
                        }
                    } label: {
                        Label("Arrange: \(viewModel.modelSortOrder.rawValue)", systemImage: "arrow.up.arrow.down")
                            .font(.caption)
                    }
                    .buttonStyle(.bordered)
                    Spacer()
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
                    Text("Installed (\(viewModel.arrangedInstalledModels.count))").tag(0)
                    Text("Featured (\(viewModel.arrangedCuratedModels.count))").tag(1)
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
            let target = projectorTarget
            projectorTarget = nil
            if case let .success(urls) = result, let picked = urls.first {
                if let target {
                    viewModel.importProjector(for: target, from: picked)
                } else {
                    viewModel.importLocalFile(picked)
                }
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
        .sheet(item: $renamingModel) { model in
            NavigationStack {
                Form {
                    TextField("Display Name", text: $renameDraft)
                }
                .navigationTitle("Rename Model")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { renamingModel = nil }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            viewModel.renameModel(model.id, to: renameDraft)
                            renamingModel = nil
                        }
                        .disabled(renameDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
            .presentationDetents([.medium])
        }
    }

    private var installedList: some View {
        let models = viewModel.arrangedInstalledModels
        return List {
            if models.isEmpty {
                ContentUnavailableView(
                    viewModel.installedModels.isEmpty ? "No Local GGUF Models" : "No Models Match Filter",
                    systemImage: "cpu",
                    description: Text(viewModel.installedModels.isEmpty
                        ? "Import a .gguf file or download one from Featured / Hugging Face."
                        : "Turn off 'Runnable Only' or pick a larger RAM profile.")
                )
            } else {
                ForEach(Array(models.enumerated()), id: \.element.id) { index, model in
                    let isLoaded: Bool = {
                        if case let .ready(m, _) = viewModel.engineState, m.id == model.id { return true }
                        if case let .generating(m, _) = viewModel.engineState, m.id == model.id { return true }
                        return false
                    }()
                    let compat = viewModel.compatibility(for: model.sizeBytes)

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            HStack(spacing: 4) {
                                if model.isPinned {
                                    Image(systemName: "star.fill").foregroundStyle(.yellow).font(.caption)
                                }
                                Text(model.name).font(.headline)
                            }
                            Spacer()
                            AvailabilityBadgeView(compat: compat)
                        }
                        Text(compat.detail)
                            .font(.caption2.monospaced())
                            .foregroundStyle(availabilityTint(compat.availability))
                        HStack(spacing: 6) {
                            Text("\(formatByteCount(model.sizeBytes)) • \(model.quantization ?? "GGUF") • \(compat.speedTier)")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                            if model.mmprojPath != nil {
                                Label("Vision", systemImage: "eye")
                                    .font(.caption2.bold())
                                    .foregroundStyle(.mint)
                            }
                        }

                        HStack(spacing: 10) {
                            if isLoaded {
                                Button("Unload") { viewModel.unloadModel() }
                                    .buttonStyle(.bordered)
                            } else {
                                Button("Load") { viewModel.loadModel(model) }
                                    .buttonStyle(.borderedProminent)
                            }
                            Spacer()
                            Button { viewModel.togglePinModel(model.id) } label: {
                                Image(systemName: model.isPinned ? "star.fill" : "star")
                                    .foregroundStyle(model.isPinned ? .yellow : .secondary)
                            }
                            .buttonStyle(.borderless)
                            Button { viewModel.moveModel(model.id, delta: -1) } label: {
                                Image(systemName: "arrow.up")
                            }
                            .buttonStyle(.borderless)
                            .disabled(index == 0)
                            Button { viewModel.moveModel(model.id, delta: 1) } label: {
                                Image(systemName: "arrow.down")
                            }
                            .buttonStyle(.borderless)
                            .disabled(index == models.count - 1)
                            Button {
                                renameDraft = model.name
                                renamingModel = model
                            } label: {
                                Image(systemName: "pencil")
                            }
                            .buttonStyle(.borderless)
                            Button {
                                if model.mmprojPath != nil {
                                    viewModel.removeProjector(from: model)
                                } else {
                                    projectorTarget = model
                                    showFileImporter = true
                                }
                            } label: {
                                Image(systemName: model.mmprojPath != nil ? "eye.slash" : "photo.badge.plus")
                            }
                            .buttonStyle(.borderless)
                            .help(model.mmprojPath != nil ? "Remove vision projector" : "Attach vision projector (mmproj)")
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
        List(viewModel.arrangedCuratedModels) { item in
            let installed = viewModel.installedModels.contains { $0.fileName == item.fileName }
            let compat = viewModel.compatibility(for: item.approxSizeBytes)
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(item.displayName).font(.headline)
                    Spacer()
                    AvailabilityBadgeView(compat: compat)
                }
                Text(compat.detail)
                    .font(.caption2.monospaced())
                    .foregroundStyle(availabilityTint(compat.availability))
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
                    List(viewModel.arrangedRepoFiles) { file in
                        let compat = viewModel.compatibility(for: file.sizeBytes)
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(file.fileName).font(.subheadline.bold())
                                Text(compat.detail)
                                    .font(.caption2.monospaced())
                                    .foregroundStyle(availabilityTint(compat.availability))
                                HStack(spacing: 6) {
                                    Text(formatByteCount(file.sizeBytes)).font(.caption.monospaced()).foregroundStyle(.secondary)
                                    if file.isProjector {
                                        Text("Vision projector").font(.caption.monospaced()).foregroundStyle(.mint)
                                    } else {
                                        if let q = file.quantization {
                                            Text(q).font(.caption.monospaced()).foregroundStyle(.blue)
                                        }
                                        AvailabilityBadgeView(compat: compat)
                                    }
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

private func availabilityTint(_ availability: ModelAvailability) -> Color {
    switch availability {
    case .recommended: return .mint
    case .tight: return .orange
    case .insufficientRam: return .red
    }
}

private struct AvailabilityBadgeView: View {
    let compat: ModelCompatibility

    var body: some View {
        let color = availabilityTint(compat.availability)
        Text(compat.availability.rawValue)
            .font(.caption2.monospaced())
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.16))
            .clipShape(RoundedRectangle(cornerRadius: 5))
    }
}
