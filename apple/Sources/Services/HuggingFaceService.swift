import Foundation

final class HuggingFaceService {
    private let store: StudioStore

    init(store: StudioStore) {
        self.store = store
    }

    let curatedModels: [CuratedModel] = [
        CuratedModel(
            displayName: "Qwen 2.5 1.5B Instruct",
            repoId: "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName: "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            approxSizeLabel: "~1.12 GB",
            approxSizeBytes: 1_120_000_000,
            quantization: "Q4_K_M",
            summary: "Fast, reliable coding & general assistant. Ideal for iPhone, iPad, and Mac.",
            minRamGb: 4
        ),
        CuratedModel(
            displayName: "Llama 3.2 1B Instruct",
            repoId: "bartowski/Llama-3.2-1B-Instruct-GGUF",
            fileName: "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            approxSizeLabel: "~0.81 GB",
            approxSizeBytes: 810_000_000,
            quantization: "Q4_K_M",
            summary: "Ultra-fast compact model tuned for instant responses on iPhone.",
            minRamGb: 3
        ),
        CuratedModel(
            displayName: "Gemma 3 1B IT",
            repoId: "bartowski/google_gemma-3-1b-it-GGUF",
            fileName: "google_gemma-3-1b-it-Q4_K_M.gguf",
            approxSizeLabel: "~0.81 GB",
            approxSizeBytes: 810_000_000,
            quantization: "Q4_K_M",
            summary: "Google Gemma 3 edge model accelerated with Apple Metal.",
            minRamGb: 3
        ),
        CuratedModel(
            displayName: "Llama 3.2 3B Instruct",
            repoId: "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName: "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            approxSizeLabel: "~2.02 GB",
            approxSizeBytes: 2_020_000_000,
            quantization: "Q4_K_M",
            summary: "Strong reasoning and instruction following for iPhone Pro, iPad, and Mac.",
            minRamGb: 6
        ),
        CuratedModel(
            displayName: "Qwen 2.5 3B Instruct",
            repoId: "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName: "qwen2.5-3b-instruct-q4_k_m.gguf",
            approxSizeLabel: "~2.10 GB",
            approxSizeBytes: 2_100_000_000,
            quantization: "Q4_K_M",
            summary: "Great structured JSON and multilingual performance for iPad and Mac.",
            minRamGb: 6
        )
    ]

    func searchRepos(query: String, hfToken: String) async throws -> [HfModelRepo] {
        let clean = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let q = (clean.isEmpty ? "gguf" : clean).addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "gguf"
        let url = URL(string: "https://huggingface.co/api/models?search=\(q)&filter=gguf&sort=downloads&direction=-1&limit=25")!
        var req = URLRequest(url: url)
        applyAuth(&req, token: hfToken)
        let (data, resp) = try await URLSession.shared.data(for: req)
        try validateHttp(resp)

        guard let arr = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            return []
        }
        return arr.compactMap { item in
            guard let id = item["id"] as? String else { return nil }
            return HfModelRepo(
                repoId: id,
                downloads: item["downloads"] as? Int ?? 0,
                likes: item["likes"] as? Int ?? 0
            )
        }
    }

    func listGgufFiles(repoId: String, hfToken: String) async throws -> [HfGgufFile] {
        guard repoId.range(of: #"^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$"#, options: .regularExpression) != nil else {
            throw NSError(domain: "HF", code: 400, userInfo: [NSLocalizedDescriptionKey: "Invalid repo ID."])
        }
        let url = URL(string: "https://huggingface.co/api/models/\(repoId)/tree/main")!
        var req = URLRequest(url: url)
        applyAuth(&req, token: hfToken)
        let (data, resp) = try await URLSession.shared.data(for: req)
        try validateHttp(resp)

        guard let arr = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            return []
        }
        return arr.compactMap { item in
            guard let path = item["path"] as? String, path.lowercased().hasSuffix(".gguf") else { return nil }
            let lfs = item["lfs"] as? [String: Any]
            let size = (lfs?["size"] as? NSNumber)?.int64Value ?? (item["size"] as? NSNumber)?.int64Value ?? 0
            guard let downloadUrl = URL(string: "https://huggingface.co/\(repoId)/resolve/main/\(path)?download=true") else {
                return nil
            }
            return HfGgufFile(
                repoId: repoId,
                fileName: URL(fileURLWithPath: path).lastPathComponent,
                sizeBytes: size,
                downloadUrl: downloadUrl,
                quantization: extractQuantTag(from: path)
            )
        }.sorted { $0.sizeBytes < $1.sizeBytes }
    }

    func downloadModel(
        repoId: String,
        fileName: String,
        downloadUrl: URL,
        displayName: String,
        hfToken: String,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async throws -> LocalModel {
        try validateHuggingFaceUrl(downloadUrl)
        let safeName = store.sanitizeFileName(fileName)
        let finalUrl = store.modelsDir.appendingPathComponent(safeName)
        let partUrl = store.modelsDir.appendingPathComponent("\(safeName).part")

        var existingBytes: Int64 = 0
        if let attrs = try? FileManager.default.attributesOfItem(atPath: partUrl.path),
           let sz = (attrs[.size] as? NSNumber)?.int64Value {
            existingBytes = sz
        }

        var req = URLRequest(url: downloadUrl)
        applyAuth(&req, token: hfToken)
        if existingBytes > 0 {
            req.setValue("bytes=\(existingBytes)-", forHTTPHeaderField: "Range")
        }

        let (asyncBytes, response) = try await URLSession.shared.bytes(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw NSError(domain: "HF", code: -1, userInfo: [NSLocalizedDescriptionKey: "Invalid server response."])
        }
        if http.statusCode == 401 || http.statusCode == 403 {
            throw NSError(domain: "HF", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "Access denied. Add a Hugging Face token for gated repos."])
        }
        if http.statusCode == 416 {
            try? FileManager.default.removeItem(at: partUrl)
            throw NSError(domain: "HF", code: 416, userInfo: [NSLocalizedDescriptionKey: "Partial file out of sync; tap download again."])
        }
        guard (200...299).contains(http.statusCode) else {
            throw NSError(domain: "HF", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "Download failed (HTTP \(http.statusCode))."])
        }

        let isResumed = (http.statusCode == 206 && existingBytes > 0)
        if !isResumed {
            existingBytes = 0
            try? FileManager.default.removeItem(at: partUrl)
            FileManager.default.createFile(atPath: partUrl.path, contents: nil)
        }

        let totalExpected = http.expectedContentLength > 0 ? existingBytes + http.expectedContentLength : -1
        let fileHandle = try FileHandle(forWritingTo: partUrl)
        defer { try? fileHandle.close() }
        if isResumed {
            try fileHandle.seekToEnd()
        }

        var downloaded = existingBytes
        var lastReported = downloaded
        var buffer = Data()
        buffer.reserveCapacity(256 * 1024)
        onProgress(downloaded, totalExpected)

        for try await byte in asyncBytes {
            try Task.checkCancellation()
            buffer.append(byte)
            if buffer.count >= 256 * 1024 {
                try fileHandle.write(contentsOf: buffer)
                downloaded += Int64(buffer.count)
                buffer.removeAll(keepingCapacity: true)
                if downloaded - lastReported >= 512 * 1024 {
                    onProgress(downloaded, totalExpected)
                    lastReported = downloaded
                }
            }
        }
        if !buffer.isEmpty {
            try fileHandle.write(contentsOf: buffer)
            downloaded += Int64(buffer.count)
        }
        try fileHandle.synchronize()
        onProgress(downloaded, max(totalExpected, downloaded))

        guard store.hasValidGgufHeader(at: partUrl) else {
            try? FileManager.default.removeItem(at: partUrl)
            throw NSError(domain: "HF", code: -2, userInfo: [NSLocalizedDescriptionKey: "Downloaded file failed GGUF header verification."])
        }

        if FileManager.default.fileExists(atPath: finalUrl.path) {
            try FileManager.default.removeItem(at: finalUrl)
        }
        try FileManager.default.moveItem(at: partUrl, to: finalUrl)

        let model = LocalModel(
            name: displayName,
            fileName: finalUrl.lastPathComponent,
            filePath: finalUrl.path,
            sizeBytes: downloaded,
            source: .huggingFace,
            repoId: repoId,
            quantization: extractQuantTag(from: finalUrl.lastPathComponent)
        )
        _ = store.registerModel(model)
        return model
    }

    private func applyAuth(_ request: inout URLRequest, token: String) {
        request.setValue("LocalAIStudio-Apple/0.1.0", forHTTPHeaderField: "User-Agent")
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            request.setValue("Bearer \(trimmed)", forHTTPHeaderField: "Authorization")
        }
    }

    private func validateHttp(_ response: URLResponse) throws {
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? -1
            throw NSError(domain: "HF", code: code, userInfo: [NSLocalizedDescriptionKey: "Hugging Face request failed (HTTP \(code))."])
        }
    }

    private func validateHuggingFaceUrl(_ url: URL) throws {
        guard url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased(),
              host == "huggingface.co" || host.hasSuffix(".huggingface.co") else {
            throw NSError(domain: "HF", code: 403, userInfo: [NSLocalizedDescriptionKey: "Downloads are restricted to HTTPS huggingface.co URLs."])
        }
    }
}
