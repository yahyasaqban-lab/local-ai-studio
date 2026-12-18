import Foundation

enum AppleEngineState: Equatable {
    case idle
    case loading(LocalModel)
    case ready(LocalModel, NativeModelInfo)
    case generating(LocalModel, NativeModelInfo)
    case error(String)
}

enum AppleGenerationEvent {
    case token(String)
    case completed(GenerationMetrics)
    case failed(String)
}

private final class CallbackContext {
    let continuation: AsyncStream<AppleGenerationEvent>.Continuation
    var pendingBytes = Data()

    init(continuation: AsyncStream<AppleGenerationEvent>.Continuation) {
        self.continuation = continuation
    }

    func pushBytes(_ ptr: UnsafePointer<UInt8>, count: Int) {
        pendingBytes.append(ptr, count: count)
        if let valid = decodeValidUtf8Prefix() {
            continuation.yield(.token(valid))
        }
    }

    func flushRemaining() {
        if !pendingBytes.isEmpty {
            let text = String(decoding: pendingBytes, as: UTF8.self)
            pendingBytes.removeAll()
            if !text.isEmpty {
                continuation.yield(.token(text))
            }
        }
    }

    private func decodeValidUtf8Prefix() -> String? {
        guard !pendingBytes.isEmpty else { return nil }
        if let str = String(data: pendingBytes, encoding: .utf8) {
            pendingBytes.removeAll()
            return str
        }
        // Hold up to 3 trailing bytes in case a multi-byte UTF-8 scalar spans tokens
        let maxTrim = min(3, pendingBytes.count)
        for trim in 1...maxTrim {
            let prefixLen = pendingBytes.count - trim
            if prefixLen <= 0 { break }
            let prefix = pendingBytes.prefix(prefixLen)
            if let str = String(data: prefix, encoding: .utf8) {
                pendingBytes = Data(pendingBytes.suffix(trim))
                return str
            }
        }
        return nil
    }
}

final class LlamaEngineService: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.localaistudio.apple.llama", qos: .userInitiated)
    private var handle: UnsafeMutableRawPointer?

    func loadModel(model: LocalModel, settings: RunSettings) async throws -> NativeModelInfo {
        try await withCheckedThrowingContinuation { continuation in
            queue.async { [weak self] in
                guard let self else { return }
                if let existing = self.handle {
                    las_unload_model(existing)
                    self.handle = nil
                }

                guard let raw = model.filePath.withCString({ pathPtr in
                    las_load_model(
                        pathPtr,
                        Int32(settings.contextLength),
                        Int32(settings.threads),
                        512,
                        Int32(settings.gpuLayers)
                    )
                }) else {
                    continuation.resume(throwing: NSError(
                        domain: "LlamaEngine",
                        code: -1,
                        userInfo: [NSLocalizedDescriptionKey: "Failed to load \(model.name). Verify RAM and GGUF compatibility."]
                    ))
                    return
                }

                self.handle = raw
                if let projector = model.mmprojPath, FileManager.default.fileExists(atPath: projector) {
                    // A projector that fails to load leaves the model usable for text.
                    _ = projector.withCString { las_load_projector(raw, $0, Int32(settings.threads), settings.gpuLayers != 0) }
                }
                var info = NativeModelInfo()
                if let cJson = las_get_model_info_json(raw) {
                    let jsonStr = String(cString: cJson)
                    las_free_string(cJson)
                    if let data = jsonStr.data(using: .utf8),
                       let decoded = try? JSONDecoder().decode(NativeModelInfo.self, from: data) {
                        info = decoded
                    }
                }
                continuation.resume(returning: info)
            }
        }
    }

    func unloadModel() async {
        await withCheckedContinuation { continuation in
            queue.async { [weak self] in
                if let raw = self?.handle {
                    las_unload_model(raw)
                    self?.handle = nil
                }
                continuation.resume()
            }
        }
    }

    func clearKvCache() {
        queue.async { [weak self] in
            if let raw = self?.handle {
                las_clear_kv_cache(raw)
            }
        }
    }

    func cancelGeneration() {
        if let raw = handle {
            las_cancel_generation(raw)
        }
    }

    func generateChat(
        systemInstruction: String,
        messages: [ChatMessage],
        settings: RunSettings
    ) -> AsyncStream<AppleGenerationEvent> {
        AsyncStream { continuation in
            queue.async { [weak self] in
                guard let self, let raw = self.handle else {
                    continuation.yield(.failed("No model loaded."))
                    continuation.finish()
                    return
                }

                var roles: [String] = []
                var contents: [String] = []
                if !systemInstruction.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    roles.append("system")
                    contents.append(systemInstruction)
                }
                // One marker per image, ahead of the text, in the same order as the image bytes.
                var images: [Data] = []
                var missingImages = 0
                let marker = messages.contains { !$0.imagePaths.isEmpty } ? String(cString: las_media_marker()) : ""
                for msg in messages {
                    roles.append(msg.role.rawValue)
                    let readable = msg.imagePaths.compactMap { path -> Data? in
                        let data = try? Data(contentsOf: URL(fileURLWithPath: path))
                        if data == nil { missingImages += 1 }
                        return data
                    }
                    images.append(contentsOf: readable)
                    contents.append(String(repeating: marker + "\n", count: readable.count) + msg.content)
                }
                if missingImages > 0 {
                    continuation.yield(.failed("\(missingImages) attached image(s) are missing from storage."))
                    continuation.finish()
                    return
                }
                // Copy image bytes into stable C buffers for the duration of the call.
                let imageBuffers: [UnsafeMutablePointer<UInt8>] = images.map { data in
                    let buf = UnsafeMutablePointer<UInt8>.allocate(capacity: max(1, data.count))
                    data.copyBytes(to: buf, count: data.count)
                    return buf
                }
                let imagePtrs = UnsafeMutablePointer<UnsafePointer<UInt8>?>.allocate(capacity: max(1, images.count))
                let imageSizes = UnsafeMutablePointer<Int>.allocate(capacity: max(1, images.count))
                for (i, buf) in imageBuffers.enumerated() {
                    imagePtrs[i] = UnsafePointer(buf)
                    imageSizes[i] = images[i].count
                }
                defer {
                    imageBuffers.forEach { $0.deallocate() }
                    imagePtrs.deallocate()
                    imageSizes.deallocate()
                }

                let cRoles = roles.map { strdup($0) }
                let cContents = contents.map { strdup($0) }
                let cStops = settings.stopSequences.map { strdup($0) }
                defer {
                    cRoles.forEach { free($0) }
                    cContents.forEach { free($0) }
                    cStops.forEach { free($0) }
                }

                let ctx = CallbackContext(continuation: continuation)
                let ctxPtr = Unmanaged.passRetained(ctx).toOpaque()
                defer { Unmanaged<CallbackContext>.fromOpaque(ctxPtr).release() }

                let onToken: las_token_cb = { bytes, len, ud in
                    guard let bytes, let ud else { return }
                    let context = Unmanaged<CallbackContext>.fromOpaque(ud).takeUnretainedValue()
                    context.pushBytes(bytes, count: len)
                }

                let onComplete: las_complete_cb = { promptTok, genTok, ttftMs, totalMs, ud in
                    guard let ud else { return }
                    let context = Unmanaged<CallbackContext>.fromOpaque(ud).takeUnretainedValue()
                    context.flushRemaining()
                    context.continuation.yield(.completed(GenerationMetrics(
                        promptTokens: Int(promptTok),
                        generatedTokens: Int(genTok),
                        ttftMs: ttftMs,
                        totalMs: totalMs
                    )))
                }

                let onError: las_error_cb = { msg, ud in
                    guard let ud else { return }
                    let context = Unmanaged<CallbackContext>.fromOpaque(ud).takeUnretainedValue()
                    let text = msg.map { String(cString: $0) } ?? "Generation failed"
                    context.continuation.yield(.failed(text))
                }

                let grammar = settings.resolvedGrammar()

                cRoles.withUnsafeBufferPointer { rolesBuf in
                    cContents.withUnsafeBufferPointer { contentsBuf in
                        cStops.withUnsafeBufferPointer { stopsBuf in
                            let rolesConst = rolesBuf.baseAddress.map { UnsafePointer<UnsafePointer<CChar>?>(OpaquePointer($0)) }
                            let contentsConst = contentsBuf.baseAddress.map { UnsafePointer<UnsafePointer<CChar>?>(OpaquePointer($0)) }
                            let stopsConst = stopsBuf.baseAddress.map { UnsafePointer<UnsafePointer<CChar>?>(OpaquePointer($0)) }
                            grammar.withCString { grammarPtr in
                                _ = las_generate_chat(
                                    raw,
                                    rolesConst,
                                    contentsConst,
                                    Int32(roles.count),
                                    images.isEmpty ? nil : UnsafePointer(imagePtrs),
                                    images.isEmpty ? nil : UnsafePointer(imageSizes),
                                    Int32(images.count),
                                    stopsConst,
                                    Int32(cStops.count),
                                    grammarPtr,
                                    Float(settings.temperature),
                                    Float(settings.topP),
                                    Int32(settings.topK),
                                    Float(settings.minP),
                                    Float(settings.repeatPenalty),
                                    Int32(settings.maxTokens),
                                    Int32(settings.seed),
                                    onToken,
                                    onComplete,
                                    onError,
                                    ctxPtr
                                )
                            }
                        }
                    }
                }
                continuation.finish()
            }
        }
    }

    deinit {
        if let raw = handle {
            las_unload_model(raw)
        }
    }
}
