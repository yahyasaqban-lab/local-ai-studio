import Foundation

final class StudioStore {
    let appSupportDir: URL
    let modelsDir: URL
    private let modelsIndexUrl: URL
    private let sessionsUrl: URL
    private let tokenUrl: URL

    init() {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        self.appSupportDir = base.appendingPathComponent("LocalAIStudio", isDirectory: true)
        self.modelsDir = appSupportDir.appendingPathComponent("models", isDirectory: true)
        self.modelsIndexUrl = appSupportDir.appendingPathComponent("models_index.json")
        self.sessionsUrl = appSupportDir.appendingPathComponent("sessions.json")
        self.tokenUrl = appSupportDir.appendingPathComponent("hf_token.txt")

        try? FileManager.default.createDirectory(at: modelsDir, withIntermediateDirectories: true)
    }

    func loadModels() -> [LocalModel] {
        var saved: [LocalModel] = []
        if let data = try? Data(contentsOf: modelsIndexUrl),
           let decoded = try? JSONDecoder().decode([LocalModel].self, from: data) {
            saved = decoded
                .filter { FileManager.default.fileExists(atPath: $0.filePath) && !isProjectorFileName($0.fileName) }
                .map { m in
                    var m = m
                    if let p = m.mmprojPath, !FileManager.default.fileExists(atPath: p) { m.mmprojPath = nil }
                    return m
                }
        }

        let knownPaths = Set(saved.map { $0.filePath })
        if let files = try? FileManager.default.contentsOfDirectory(at: modelsDir, includingPropertiesForKeys: [.fileSizeKey]) {
            for file in files where file.pathExtension.lowercased() == "gguf" && !knownPaths.contains(file.path)
                && !isProjectorFileName(file.lastPathComponent) {
                if hasValidGgufHeader(at: file) {
                    let size = (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0
                    saved.append(LocalModel(
                        name: file.deletingPathExtension().lastPathComponent,
                        fileName: file.lastPathComponent,
                        filePath: file.path,
                        sizeBytes: size,
                        source: .localImport,
                        quantization: extractQuantTag(from: file.lastPathComponent)
                    ))
                }
            }
        }
        let sorted = saved.sorted {
            if $0.isPinned != $1.isPinned { return $0.isPinned && !$1.isPinned }
            if $0.sortIndex != $1.sortIndex { return $0.sortIndex < $1.sortIndex }
            return $0.addedAt > $1.addedAt
        }
        saveModels(sorted)
        return sorted
    }

    func saveModels(_ models: [LocalModel]) {
        if let data = try? JSONEncoder().encode(models) {
            try? data.write(to: modelsIndexUrl, options: .atomic)
        }
    }

    func registerModel(_ model: LocalModel) -> [LocalModel] {
        var existing = loadModels().filter { $0.filePath != model.filePath }
        existing.insert(model, at: 0)
        saveModels(existing)
        return existing
    }

    // MARK: - Vision attachments and projectors

    var attachmentsDir: URL {
        let dir = appSupportDir.appendingPathComponent("attachments", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// Copies a picked image into app storage (PNG/JPEG/BMP/GIF, up to 20 MB) and returns its path.
    func saveAttachment(from pickedUrl: URL) throws -> String {
        let needsStop = pickedUrl.startAccessingSecurityScopedResource()
        defer { if needsStop { pickedUrl.stopAccessingSecurityScopedResource() } }
        let ext = pickedUrl.pathExtension.lowercased()
        guard ["png", "jpg", "jpeg", "bmp", "gif"].contains(ext) else {
            throw NSError(domain: "StudioStore", code: 10, userInfo: [NSLocalizedDescriptionKey: "Unsupported image type (.\(ext)). Use PNG, JPEG, BMP or GIF."])
        }
        let data = try Data(contentsOf: pickedUrl)
        return try saveAttachment(data: data, ext: ext)
    }

    func saveAttachment(data: Data, ext: String) throws -> String {
        guard data.count <= 20 * 1024 * 1024 else {
            throw NSError(domain: "StudioStore", code: 11, userInfo: [NSLocalizedDescriptionKey: "Image must be under 20 MB."])
        }
        let target = attachmentsDir.appendingPathComponent("\(UUID().uuidString).\(ext)")
        try data.write(to: target, options: .atomic)
        return target.path
    }

    /// Copies an mmproj GGUF into the models folder and links it to the model.
    func importProjector(for modelId: UUID, from pickedUrl: URL) throws -> [LocalModel] {
        let needsStop = pickedUrl.startAccessingSecurityScopedResource()
        defer { if needsStop { pickedUrl.stopAccessingSecurityScopedResource() } }
        guard hasValidGgufHeader(at: pickedUrl) else {
            throw NSError(domain: "StudioStore", code: 12, userInfo: [NSLocalizedDescriptionKey: "Not a valid GGUF projector file."])
        }
        var name = sanitizeFileName(pickedUrl.lastPathComponent)
        if !isProjectorFileName(name) { name = "mmproj-" + name }
        var target = modelsDir.appendingPathComponent(name)
        var counter = 2
        while FileManager.default.fileExists(atPath: target.path) {
            target = modelsDir.appendingPathComponent("\((name as NSString).deletingPathExtension)_\(counter).gguf")
            counter += 1
        }
        try FileManager.default.copyItem(at: pickedUrl, to: target)
        return setModelProjector(modelId, path: target.path)
    }

    /// Links a vision projector to one model; nil removes it.
    func setModelProjector(_ modelId: UUID, path: String?) -> [LocalModel] {
        var models = loadModels()
        if let i = models.firstIndex(where: { $0.id == modelId }) { models[i].mmprojPath = path }
        saveModels(models)
        return models
    }

    /// Links a downloaded projector to the repo's installed models that have none. Returns how many were linked.
    func linkDownloadedProjector(_ projector: LocalModel) -> Int {
        guard let repo = projector.repoId else { return 0 }
        var models = loadModels()
        var linked = 0
        for i in models.indices where models[i].repoId == repo && models[i].mmprojPath == nil {
            models[i].mmprojPath = projector.filePath
            linked += 1
        }
        saveModels(models)
        return linked
    }

    func deleteModel(_ model: LocalModel) -> [LocalModel] {
        let url = URL(fileURLWithPath: model.filePath).standardizedFileURL
        if url.path.hasPrefix(modelsDir.standardizedFileURL.path) {
            try? FileManager.default.removeItem(at: url)
        }
        let updated = loadModels().filter { $0.id != model.id }
        saveModels(updated)
        return updated
    }

    func importLocalGguf(from pickedUrl: URL) throws -> LocalModel {
        let needsStop = pickedUrl.startAccessingSecurityScopedResource()
        defer {
            if needsStop { pickedUrl.stopAccessingSecurityScopedResource() }
        }

        guard pickedUrl.pathExtension.lowercased() == "gguf" else {
            throw NSError(domain: "StudioStore", code: 1, userInfo: [NSLocalizedDescriptionKey: "Selected file must have a .gguf extension."])
        }
        guard hasValidGgufHeader(at: pickedUrl) else {
            throw NSError(domain: "StudioStore", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid GGUF file (missing GGUF magic header)."])
        }

        let safeName = sanitizeFileName(pickedUrl.lastPathComponent)
        var target = modelsDir.appendingPathComponent(safeName)
        var counter = 2
        while FileManager.default.fileExists(atPath: target.path) {
            let stem = (safeName as NSString).deletingPathExtension
            target = modelsDir.appendingPathComponent("\(stem)_\(counter).gguf")
            counter += 1
        }

        try FileManager.default.copyItem(at: pickedUrl, to: target)
        let attrs = try FileManager.default.attributesOfItem(atPath: target.path)
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        let model = LocalModel(
            name: target.deletingPathExtension().lastPathComponent,
            fileName: target.lastPathComponent,
            filePath: target.path,
            sizeBytes: size,
            source: .localImport,
            quantization: extractQuantTag(from: target.lastPathComponent)
        )
        _ = registerModel(model)
        return model
    }

    func loadSessions() -> [ChatSession] {
        if let data = try? Data(contentsOf: sessionsUrl),
           let decoded = try? JSONDecoder().decode([ChatSession].self, from: data),
           !decoded.isEmpty {
            return decoded.sorted { $0.updatedAt > $1.updatedAt }
        }
        let fresh = [ChatSession()]
        saveSessions(fresh)
        return fresh
    }

    func saveSessions(_ sessions: [ChatSession]) {
        if let data = try? JSONEncoder().encode(sessions) {
            try? data.write(to: sessionsUrl, options: .atomic)
        }
    }

    let secrets = KeychainSecretStore()

    /// Reads the Hugging Face token from the Keychain, first moving any token left in the
    /// old plaintext `hf_token.txt` into it. The file is deleted only once the Keychain holds it.
    func loadHfToken() -> String {
        if FileManager.default.fileExists(atPath: tokenUrl.path) {
            let legacy = ((try? String(contentsOf: tokenUrl, encoding: .utf8)) ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if legacy.isEmpty || !secrets.get(.huggingFace).isEmpty || secrets.set(.huggingFace, legacy) {
                try? FileManager.default.removeItem(at: tokenUrl)
            } else {
                return legacy
            }
        }
        return secrets.get(.huggingFace)
    }

    func saveHfToken(_ token: String) {
        secrets.set(.huggingFace, token)
    }

    func sanitizeFileName(_ raw: String) -> String {
        let base = URL(fileURLWithPath: raw).lastPathComponent
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-")
        let filtered = String(base.unicodeScalars.map { allowed.contains($0) ? Character($0) : "_" })
        let nonEmpty = filtered.isEmpty ? "model.gguf" : filtered
        return nonEmpty.hasPrefix(".") ? String(nonEmpty.dropFirst()) : nonEmpty
    }

    func hasValidGgufHeader(at url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        guard let bytes = try? handle.read(upToCount: 4), bytes.count == 4 else { return false }
        return bytes == Data([0x47, 0x47, 0x55, 0x46]) // "GGUF"
    }
}
