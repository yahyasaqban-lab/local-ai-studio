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
            saved = decoded.filter { FileManager.default.fileExists(atPath: $0.filePath) }
        }

        let knownPaths = Set(saved.map { $0.filePath })
        if let files = try? FileManager.default.contentsOfDirectory(at: modelsDir, includingPropertiesForKeys: [.fileSizeKey]) {
            for file in files where file.pathExtension.lowercased() == "gguf" && !knownPaths.contains(file.path) {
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
