import Foundation
import Network
import Darwin

enum AppleWorkbenchBackend: String, CaseIterable, Identifiable {
    case localGguf = "Local GGUF"
    case utaAgent = "UTA Agent"
    case hayulaAgent = "Hayula Agent"
    var id: String { rawValue }
}

struct UtaServerStatus: Equatable {
    var isRunning: Bool = false
    var port: Int = 8080
    var allowLan: Bool = false
    var bearerToken: String = ""
    var lanIp: String = detectAppleLanIpv4()
    var error: String?

    var localBaseUrl: String { "http://localhost:\(port)/v1" }
    var lanBaseUrl: String { "http://\(lanIp):\(port)/v1" }
    var preferredEndpointForUta: String {
        allowLan && lanIp != "127.0.0.1" ? lanBaseUrl : localBaseUrl
    }
}

struct UtaRequestLogEntry: Identifiable, Equatable {
    var id: UUID = UUID()
    var timestamp: String
    var method: String
    var path: String
    var model: String
    var summary: String
}

struct UtaDaemonSnapshot: Equatable {
    var reachable: Bool = false
    var baseUrl: String = "http://127.0.0.1:8765"
    var version: String = ""
    var cwd: String = ""
    var activeModel: String = ""
    var activeProvider: String = ""
    var configuredBaseUrl: String = ""
    var permissionMode: String = "ask"
    var tools: [String] = []
    var statusMessage: String = "Not checked yet"
}

func detectAppleLanIpv4() -> String {
    var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddrPtr) == 0, let firstAddr = ifaddrPtr else {
        return "127.0.0.1"
    }
    defer { freeifaddrs(ifaddrPtr) }

    var fallback = "127.0.0.1"
    for ptr in sequence(first: firstAddr, next: { $0.pointee.ifa_next }) {
        let iface = ptr.pointee
        guard let addr = iface.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) else { continue }
        let flags = Int32(iface.ifa_flags)
        if (flags & IFF_UP) == 0 || (flags & IFF_LOOPBACK) != 0 { continue }

        let name = String(cString: iface.ifa_name)
        var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        let res = getnameinfo(
            addr,
            socklen_t(addr.pointee.sa_len),
            &hostname,
            socklen_t(hostname.count),
            nil,
            0,
            NI_NUMERICHOST
        )
        if res == 0 {
            let ip = String(cString: hostname)
            if name == "en0" || name == "en1" {
                return ip
            }
            if fallback == "127.0.0.1" {
                fallback = ip
            }
        }
    }
    return fallback
}

func isAppleLoopbackOrPrivateLanHost(_ rawHost: String) -> Bool {
    let host = rawHost.lowercased()
    if host == "localhost" || host == "::1" || host == "[::1]" || host.hasSuffix(".local") {
        return true
    }
    let parts = host.split(separator: ".").compactMap { Int($0) }
    if parts.count == 4 && parts.allSatisfy({ (0...255).contains($0) }) {
        let a = parts[0]
        let b = parts[1]
        if a == 127 || a == 10 { return true }
        if a == 192 && b == 168 { return true }
        if a == 172 && (16...31).contains(b) { return true }
    }
    return false
}

private func jsonEscape(_ text: String) -> String {
    guard let data = try? JSONSerialization.data(withJSONObject: [text]),
          let raw = String(data: data, encoding: .utf8),
          raw.count >= 2 else {
        return "\"\""
    }
    return String(raw.dropFirst().dropLast())
}

/// Embedded OpenAI-compatible HTTP/1.1 + SSE server using Network.framework (`NWListener`)
/// so Uta v7.1 (`config.py` auto-discovery on `:8080`, `:1234`, `:3456`) can use Local AI Studio on Mac/iPad/iPhone.
final class UtaLocalServer: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.localaistudio.apple.uta-http", qos: .userInitiated)
    private var listener: NWListener?
    private var bearerToken: String = ""

    private let engine: LlamaEngineService
    private let snapshotProvider: @Sendable () async -> (installed: [LocalModel], loaded: LocalModel?, settings: RunSettings)
    private let ensureLoaded: @Sendable (LocalModel) async throws -> Void
    private let onLog: @Sendable (UtaRequestLogEntry) -> Void

    init(
        engine: LlamaEngineService,
        snapshotProvider: @escaping @Sendable () async -> (installed: [LocalModel], loaded: LocalModel?, settings: RunSettings),
        ensureLoaded: @escaping @Sendable (LocalModel) async throws -> Void,
        onLog: @escaping @Sendable (UtaRequestLogEntry) -> Void
    ) {
        self.engine = engine
        self.snapshotProvider = snapshotProvider
        self.ensureLoaded = ensureLoaded
        self.onLog = onLog
    }

    func start(port: Int, allowLan: Bool, bearerToken: String) throws {
        stop()
        guard let nwPort = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else {
            throw NSError(domain: "UtaLocalServer", code: -1, userInfo: [NSLocalizedDescriptionKey: "Invalid port \(port)"])
        }

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        if !allowLan {
            params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: nwPort)
        }

        let newListener: NWListener
        if allowLan {
            newListener = try NWListener(using: params, on: nwPort)
        } else {
            newListener = try NWListener(using: params)
        }

        self.bearerToken = bearerToken.trimmingCharacters(in: .whitespacesAndNewlines)
        newListener.newConnectionHandler = { [weak self] conn in
            self?.handleConnection(conn)
        }
        newListener.start(queue: queue)
        self.listener = newListener
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        readHttpRequest(connection: connection, accumulated: Data())
    }

    private func readHttpRequest(connection: NWConnection, accumulated: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] chunk, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            var buffer = accumulated
            if let chunk { buffer.append(chunk) }

            let delimiter = Data("\r\n\r\n".utf8)
            if let headerRange = buffer.range(of: delimiter) {
                let headerData = buffer.subdata(in: 0..<headerRange.lowerBound)
                let headerText = String(decoding: headerData, as: UTF8.self)
                let lines = headerText.components(separatedBy: "\r\n")
                guard let reqLine = lines.first else {
                    connection.cancel()
                    return
                }
                let parts = reqLine.split(separator: " ")
                guard parts.count >= 2 else {
                    connection.cancel()
                    return
                }
                let method = parts[0].uppercased()
                let rawPath = String(parts[1]).components(separatedBy: "?").first ?? "/"

                var headers: [String: String] = [:]
                for line in lines.dropFirst() {
                    if let idx = line.firstIndex(of: ":") {
                        let k = line[..<idx].trimmingCharacters(in: .whitespaces).lowercased()
                        let v = line[line.index(after: idx)...].trimmingCharacters(in: .whitespaces)
                        headers[k] = v
                    }
                }

                let contentLen = min(16 * 1024 * 1024, Int(headers["content-length"] ?? "0") ?? 0)
                let bodyStart = headerRange.upperBound
                let currentBodyLen = buffer.count - bodyStart

                if currentBodyLen < contentLen && !isComplete && error == nil {
                    self.readHttpRequest(connection: connection, accumulated: buffer)
                    return
                }

                let bodyEnd = min(buffer.count, bodyStart + contentLen)
                let bodyData = bodyStart < bodyEnd ? buffer.subdata(in: bodyStart..<bodyEnd) : Data()

                Task {
                    await self.dispatchRequest(
                        connection: connection,
                        method: method,
                        path: rawPath,
                        headers: headers,
                        body: bodyData
                    )
                }
            } else if isComplete || error != nil || buffer.count > 1024 * 1024 {
                connection.cancel()
            } else {
                self.readHttpRequest(connection: connection, accumulated: buffer)
            }
        }
    }

    private func dispatchRequest(
        connection: NWConnection,
        method: String,
        path: String,
        headers: [String: String],
        body: Data
    ) async {
        if method == "OPTIONS" {
            sendJson(connection: connection, status: 200, json: "{}")
            return
        }

        if !bearerToken.isEmpty {
            let auth = headers["authorization"] ?? ""
            if auth != "Bearer \(bearerToken)" {
                sendJson(connection: connection, status: 401, json: #"{"error":{"message":"Unauthorized"}}"#)
                return
            }
        }

        if method == "GET" && path == "/api/version" {
            sendJson(connection: connection, status: 200, json: #"{"version":"0.6.0-local-ai-studio"}"#)
            return
        }

        let snap = await snapshotProvider()

        if method == "GET" && (path == "/health" || path == "/api/health") {
            let active = snap.loaded?.name ?? "none"
            let resp = """
            {"status":"ok","service":"local-ai-studio-apple","uta_compatible":true,"active_model":\(jsonEscape(active))}
            """
            sendJson(connection: connection, status: 200, json: resp)
            return
        }

        if method == "GET" && (path == "/v1/models" || path == "/models") {
            var ordered: [LocalModel] = []
            if let loaded = snap.loaded { ordered.append(loaded) }
            for m in snap.installed where m.id != snap.loaded?.id {
                ordered.append(m)
            }
            let items = ordered.map { m in
                """
                {"id":\(jsonEscape(m.name)),"object":"model","owned_by":"local-ai-studio"}
                """
            }.joined(separator: ",")
            let payload = """
            {"object":"list","data":[\(items)]}
            """
            recordLog(method: "GET", path: path, model: snap.loaded?.name ?? "list", summary: "\(ordered.count) model(s)")
            sendJson(connection: connection, status: 200, json: payload)
            return
        }

        if method == "POST" && (path == "/v1/chat/completions" || path == "/chat/completions") {
            await handleChatCompletions(connection: connection, path: path, body: body, snap: snap)
            return
        }

        sendJson(connection: connection, status: 404, json: #"{"error":{"message":\#(jsonEscape("Not found: \(path)"))}}"#)
    }

    private func handleChatCompletions(
        connection: NWConnection,
        path: String,
        body: Data,
        snap: (installed: [LocalModel], loaded: LocalModel?, settings: RunSettings)
    ) async {
        guard let root = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] else {
            sendJson(connection: connection, status: 400, json: #"{"error":{"message":"Invalid JSON body"}}"#)
            return
        }

        let requestedModel = (root["model"] as? String) ?? ""
        let stream = (root["stream"] as? Bool) ?? false

        let targetModel: LocalModel? = {
            if !requestedModel.isEmpty && requestedModel != "auto" {
                if let match = snap.installed.first(where: {
                    $0.name.caseInsensitiveCompare(requestedModel) == .orderedSame ||
                    $0.fileName.caseInsensitiveCompare(requestedModel) == .orderedSame
                }) {
                    return match
                }
            }
            return snap.loaded ?? snap.installed.first
        }()

        guard let targetModel else {
            sendJson(connection: connection, status: 503, json: #"{"error":{"message":"No GGUF model installed in Local AI Studio."}}"#)
            return
        }

        if snap.loaded?.id != targetModel.id {
            do {
                try await ensureLoaded(targetModel)
            } catch {
                sendJson(connection: connection, status: 500, json: #"{"error":{"message":\#(jsonEscape(error.localizedDescription))}}"#)
                return
            }
        }

        let rawMessages = (root["messages"] as? [[String: Any]]) ?? []
        var systemPrompt = ""
        var chatMessages: [ChatMessage] = []

        let toolsArray = (root["tools"] as? [[String: Any]]) ?? []
        let hasTools = !toolsArray.isEmpty

        for item in rawMessages {
            let roleStr = (item["role"] as? String) ?? "user"
            var contentText: String
            if let str = item["content"] as? String {
                contentText = str
            } else if let parts = item["content"] as? [[String: Any]] {
                contentText = parts.compactMap { $0["text"] as? String }.joined(separator: "\n")
            } else {
                contentText = ""
            }

            switch roleStr {
            case "system", "developer":
                systemPrompt = systemPrompt.isEmpty ? contentText : "\(systemPrompt)\n\n\(contentText)"
            case "assistant":
                if let calls = item["tool_calls"] as? [[String: Any]] {
                    for c in calls {
                        let fn = (c["function"] as? [String: Any]) ?? [:]
                        let name = (fn["name"] as? String) ?? ""
                        let argsRaw = (fn["arguments"] as? String) ?? "{}"
                        let args = (try? JSONSerialization.jsonObject(with: Data(argsRaw.utf8))) ?? [String: Any]()
                        if let d = try? JSONSerialization.data(withJSONObject: ["name": name, "arguments": args]),
                           let s = String(data: d, encoding: .utf8) {
                            contentText += "\n<tool_call>\(s)</tool_call>"
                        }
                    }
                }
                chatMessages.append(ChatMessage(role: .assistant, content: contentText.trimmingCharacters(in: .whitespacesAndNewlines)))
            case "tool":
                let callId = (item["tool_call_id"] as? String) ?? ""
                chatMessages.append(ChatMessage(role: .user, content: "<tool_response id=\"\(callId)\">\n\(contentText)\n</tool_response>"))
            default:
                chatMessages.append(ChatMessage(role: .user, content: contentText))
            }
        }

        if hasTools {
            let spec = appleBuildToolPromptSection(toolsArray)
            systemPrompt = systemPrompt.isEmpty ? spec : "\(systemPrompt)\n\n\(spec)"
        }

        if chatMessages.isEmpty {
            sendJson(connection: connection, status: 400, json: #"{"error":{"message":"messages array cannot be empty"}}"#)
            return
        }

        var effective = snap.settings
        if let temp = root["temperature"] as? Double { effective.temperature = temp }
        if let topP = root["top_p"] as? Double { effective.topP = topP }
        if let maxTok = (root["max_tokens"] as? Int) ?? (root["max_completion_tokens"] as? Int) { effective.maxTokens = max(1, min(maxTok, 4096)) }
        if let rf = root["response_format"] as? [String: Any], (rf["type"] as? String) == "json_object" {
            effective.structuredOutputMode = .jsonObject
        }

        let compId = "chatcmpl-\(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12))"
        let created = Int(Date().timeIntervalSince1970)

        if stream {
            let header = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\n\r\n"
            await sendRaw(connection: connection, data: Data(header.utf8), closeAfter: false)

            var outTok = 0
            var tokPerSec = 0.0
            for await ev in engine.generateChat(systemInstruction: systemPrompt, messages: chatMessages, settings: effective) {
                switch ev {
                case let .token(piece):
                    let chunk = """
                    {"id":"\(compId)","object":"chat.completion.chunk","created":\(created),"model":\(jsonEscape(targetModel.name)),"choices":[{"index":0,"delta":{"content":\(jsonEscape(piece))},"finish_reason":null}]}
                    """
                    await sendRaw(connection: connection, data: Data("data: \(chunk)\n\n".utf8), closeAfter: false)
                case let .completed(m):
                    outTok = m.generatedTokens
                    tokPerSec = m.tokensPerSecond
                    let stopChunk = """
                    {"id":"\(compId)","object":"chat.completion.chunk","created":\(created),"model":\(jsonEscape(targetModel.name)),"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}
                    """
                    await sendRaw(connection: connection, data: Data("data: \(stopChunk)\n\ndata: [DONE]\n\n".utf8), closeAfter: true)
                case .failed:
                    connection.cancel()
                }
            }
            recordLog(method: "POST", path: path, model: targetModel.name, summary: String(format: "stream • %d tok (%.1f tok/s)", outTok, tokPerSec))
        } else {
            var fullText = ""
            var pTok = 0
            var gTok = 0
            var tps = 0.0
            var errMsg: String?

            for await ev in engine.generateChat(systemInstruction: systemPrompt, messages: chatMessages, settings: effective) {
                switch ev {
                case let .token(piece): fullText += piece
                case let .completed(m):
                    pTok = m.promptTokens
                    gTok = m.generatedTokens
                    tps = m.tokensPerSecond
                case let .failed(msg): errMsg = msg
                }
            }

            if let errMsg, fullText.isEmpty {
                sendJson(connection: connection, status: 500, json: #"{"error":{"message":\#(jsonEscape(errMsg))}}"#)
                return
            }

            let (cleaned, calls) = hasTools ? appleExtractToolCalls(fullText) : (fullText, [])
            var message: [String: Any] = ["role": "assistant", "content": (!calls.isEmpty && cleaned.isEmpty) ? NSNull() : cleaned]
            if !calls.isEmpty { message["tool_calls"] = calls }
            let respObj: [String: Any] = [
                "id": compId, "object": "chat.completion", "created": created, "model": targetModel.name,
                "choices": [["index": 0, "message": message, "finish_reason": calls.isEmpty ? "stop" : "tool_calls"]],
                "usage": ["prompt_tokens": pTok, "completion_tokens": gTok, "total_tokens": pTok + gTok]
            ]
            let respData = (try? JSONSerialization.data(withJSONObject: respObj)) ?? Data("{}".utf8)
            let resp = String(decoding: respData, as: UTF8.self)
            recordLog(method: "POST", path: path, model: targetModel.name, summary: String(format: "%d tok (%.1f tok/s)", gTok, tps) + (calls.isEmpty ? "" : " • \(calls.count) tool_call(s)"))
            sendJson(connection: connection, status: 200, json: resp)
        }
    }

    private func recordLog(method: String, path: String, model: String, summary: String) {
        let fmt = DateFormatter()
        fmt.dateFormat = "HH:mm:ss"
        onLog(UtaRequestLogEntry(timestamp: fmt.string(from: Date()), method: method, path: path, model: model, summary: summary))
    }

    private func sendJson(connection: NWConnection, status: Int, json: String) {
        let body = Data(json.utf8)
        let reason: String
        switch status {
        case 200: reason = "OK"
        case 400: reason = "Bad Request"
        case 401: reason = "Unauthorized"
        case 404: reason = "Not Found"
        case 503: reason = "Service Unavailable"
        default: reason = "Internal Server Error"
        }
        let header = "HTTP/1.1 \(status) \(reason)\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: \(body.count)\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Authorization, Content-Type\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\nConnection: close\r\n\r\n"
        var packet = Data(header.utf8)
        packet.append(body)
        connection.send(content: packet, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func sendRaw(connection: NWConnection, data: Data, closeAfter: Bool) async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            connection.send(content: data, completion: .contentProcessed { _ in
                if closeAfter { connection.cancel() }
                cont.resume()
            })
        }
    }
}

/// Client for Uta v7.1 unified server (`uta api` / `uta web` on `:8765`) + macOS `~/.uta/settings.json` writer.
final class UtaAgentClient: Sendable {
    func normalizeBaseUrl(_ raw: String) throws -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let candidate = (trimmed.isEmpty ? "http://127.0.0.1:8765" : trimmed).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let withScheme = (candidate.hasPrefix("http://") || candidate.hasPrefix("https://")) ? candidate : "http://\(candidate)"

        if withScheme.hasPrefix("http://") {
            let withoutScheme = String(withScheme.dropFirst("http://".count))
            let hostPort = withoutScheme.split(separator: "/").first.map(String.init) ?? ""
            let host = hostPort.split(separator: ":").first.map(String.init) ?? ""
            guard isAppleLoopbackOrPrivateLanHost(host) else {
                throw NSError(
                    domain: "UtaAgentClient",
                    code: -2,
                    userInfo: [NSLocalizedDescriptionKey: "Cleartext http:// is restricted to localhost or private LAN IPs; use https:// for remote hosts."]
                )
            }
        }
        return withScheme
    }

    func probeDaemon(rawUrl: String) async -> UtaDaemonSnapshot {
        do {
            let base = try normalizeBaseUrl(rawUrl)
            guard let healthUrl = URL(string: "\(base)/api/health") else {
                return UtaDaemonSnapshot(reachable: false, baseUrl: rawUrl, statusMessage: "Invalid URL")
            }
            var req = URLRequest(url: healthUrl)
            req.timeoutInterval = 5

            let (healthData, resp) = try await URLSession.shared.data(for: req)
            if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
                return UtaDaemonSnapshot(reachable: false, baseUrl: base, statusMessage: "Uta returned HTTP \(http.statusCode)")
            }
            let healthObj = (try? JSONSerialization.jsonObject(with: healthData)) as? [String: Any] ?? [:]

            var configObj: [String: Any] = [:]
            if let cfgUrl = URL(string: "\(base)/api/config"),
               let (cfgData, cfgResp) = try? await URLSession.shared.data(from: cfgUrl),
               (cfgResp as? HTTPURLResponse)?.statusCode == 200 {
                configObj = (try? JSONSerialization.jsonObject(with: cfgData)) as? [String: Any] ?? [:]
            }

            var tools: [String] = []
            if let toolsUrl = URL(string: "\(base)/api/tools"),
               let (toolsData, toolsResp) = try? await URLSession.shared.data(from: toolsUrl),
               (toolsResp as? HTTPURLResponse)?.statusCode == 200,
               let toolsRoot = (try? JSONSerialization.jsonObject(with: toolsData)) as? [String: Any],
               let arr = toolsRoot["tools"] as? [[String: Any]] {
                tools = arr.compactMap { item in
                    if let fn = item["function"] as? [String: Any], let name = fn["name"] as? String {
                        return name
                    }
                    return item["name"] as? String
                }
            }

            let ver = (healthObj["version"] as? String) ?? "7"
            return UtaDaemonSnapshot(
                reachable: true,
                baseUrl: base,
                version: ver,
                cwd: (healthObj["cwd"] as? String) ?? "",
                activeModel: (configObj["model"] as? String) ?? (healthObj["model"] as? String) ?? "",
                activeProvider: (configObj["provider"] as? String) ?? (healthObj["provider"] as? String) ?? "",
                configuredBaseUrl: (configObj["base_url"] as? String) ?? "",
                permissionMode: (configObj["mode"] as? String) ?? "ask",
                tools: tools,
                statusMessage: "Connected to Uta v\(ver)"
            )
        } catch {
            return UtaDaemonSnapshot(
                reachable: false,
                baseUrl: rawUrl,
                statusMessage: "Offline (\(error.localizedDescription))"
            )
        }
    }

    func pushLocalStudioConfigToUta(
        utaDaemonUrl: String,
        localStudioBaseUrl: String,
        modelName: String,
        apiKey: String
    ) async throws -> UtaDaemonSnapshot {
        let base = try normalizeBaseUrl(utaDaemonUrl)
        guard let url = URL(string: "\(base)/api/config") else {
            throw URLError(.badURL)
        }
        let providerName: String
        if localStudioBaseUrl.contains(":3456") { providerName = "hayula" }
        else if localStudioBaseUrl.contains(":1234") { providerName = "lmstudio" }
        else { providerName = "llamacpp" }

        var payload: [String: Any] = [
            "provider": providerName,
            "base_url": localStudioBaseUrl,
            "model": modelName
        ]
        if !apiKey.isEmpty { payload["api_key"] = apiKey }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)

        let (_, resp) = try await URLSession.shared.data(for: req)
        if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NSError(domain: "UtaAgentClient", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])
        }
        return await probeDaemon(rawUrl: base)
    }

    func updatePermissionMode(utaDaemonUrl: String, mode: String) async throws -> UtaDaemonSnapshot {
        let base = try normalizeBaseUrl(utaDaemonUrl)
        guard let url = URL(string: "\(base)/api/config") else { throw URLError(.badURL) }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["mode": mode])
        _ = try await URLSession.shared.data(for: req)
        return await probeDaemon(rawUrl: base)
    }

    func resetUtaHistory(utaDaemonUrl: String) async throws {
        let base = try normalizeBaseUrl(utaDaemonUrl)
        guard let url = URL(string: "\(base)/api/chat/reset") else { throw URLError(.badURL) }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data("{}".utf8)
        _ = try await URLSession.shared.data(for: req)
    }

    #if os(macOS)
    func writeLocalUtaSettingsFile(localStudioBaseUrl: String, modelName: String, apiKey: String) throws -> URL {
        let envHome = ProcessInfo.processInfo.environment["UTA_HOME"]
        let utaDir: URL
        if let envHome, !envHome.isEmpty {
            utaDir = URL(fileURLWithPath: envHome)
        } else {
            utaDir = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".uta")
        }
        try FileManager.default.createDirectory(at: utaDir, withIntermediateDirectories: true)
        let settingsUrl = utaDir.appendingPathComponent("settings.json")

        var dict: [String: Any] = [:]
        if let existingData = try? Data(contentsOf: settingsUrl),
           let parsed = (try? JSONSerialization.jsonObject(with: existingData)) as? [String: Any] {
            dict = parsed
        }
        let providerName: String
        if localStudioBaseUrl.contains(":3456") { providerName = "hayula" }
        else if localStudioBaseUrl.contains(":1234") { providerName = "lmstudio" }
        else { providerName = "llamacpp" }

        dict["provider"] = providerName
        dict["base_url"] = localStudioBaseUrl
        dict["model"] = modelName
        if !apiKey.isEmpty { dict["api_key"] = apiKey } else { dict.removeValue(forKey: "api_key") }

        let out = try JSONSerialization.data(withJSONObject: dict, options: [.prettyPrinted, .sortedKeys])
        try out.write(to: settingsUrl, options: .atomic)
        return settingsUrl
    }
    #endif

    func streamChatViaUta(utaDaemonUrl: String, messages: [ChatMessage]) -> AsyncStream<AppleGenerationEvent> {
        AsyncStream { continuation in
            let task = Task {
                do {
                    let base = try normalizeBaseUrl(utaDaemonUrl)
                    guard let url = URL(string: "\(base)/v1/chat/completions") else {
                        continuation.yield(.failed("Invalid UTA server URL"))
                        continuation.finish()
                        return
                    }
                    let msgList = messages.map { ["role": $0.role.rawValue, "content": $0.content] }
                    let bodyObj: [String: Any] = ["stream": true, "messages": msgList]

                    var req = URLRequest(url: url)
                    req.httpMethod = "POST"
                    req.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    req.timeoutInterval = 180
                    req.httpBody = try JSONSerialization.data(withJSONObject: bodyObj)

                    let startMs = Int64(Date().timeIntervalSince1970 * 1000)
                    var ttftMs: Int64 = 0
                    var count = 0

                    let (bytes, resp) = try await URLSession.shared.bytes(for: req)
                    if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
                        continuation.yield(.failed("Uta server error (HTTP \(http.statusCode)). Is 'uta api' running on \(base)?"))
                        continuation.finish()
                        return
                    }

                    for try await line in bytes.lines {
                        guard line.hasPrefix("data:") else { continue }
                        let payload = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
                        if payload == "[DONE]" { break }
                        guard let data = payload.data(using: .utf8),
                              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                              let choices = obj["choices"] as? [[String: Any]],
                              let delta = choices.first?["delta"] as? [String: Any],
                              let piece = delta["content"] as? String,
                              !piece.isEmpty else { continue }
                        if count == 0 {
                            ttftMs = Int64(Date().timeIntervalSince1970 * 1000) - startMs
                        }
                        count += 1
                        continuation.yield(.token(piece))
                    }

                    let totalMs = Int64(Date().timeIntervalSince1970 * 1000) - startMs
                    continuation.yield(.completed(GenerationMetrics(promptTokens: 0, generatedTokens: count, ttftMs: ttftMs, totalMs: totalMs)))
                } catch is CancellationError {
                } catch {
                    continuation.yield(.failed("Uta connection failed: \(error.localizedDescription)"))
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }
}

// MARK: - Tool-calling helpers (OpenAI `tools` <-> `<tool_call>` text)

func appleBuildToolPromptSection(_ tools: [[String: Any]]) -> String {
    var out = "You can call tools. Available tools:\n"
    for t in tools {
        let fn = (t["function"] as? [String: Any]) ?? t
        guard let name = fn["name"] as? String else { continue }
        out += "- \(name)"
        if let d = fn["description"] as? String, !d.isEmpty { out += ": \(d)" }
        if let p = fn["parameters"],
           let data = try? JSONSerialization.data(withJSONObject: p, options: [.sortedKeys]),
           let s = String(data: data, encoding: .utf8) {
            out += "\n  parameters (JSON schema): \(s)"
        }
        out += "\n"
    }
    out += "\nTo call a tool, reply with exactly one or more blocks of the form:\n"
    out += "<tool_call>{\"name\": \"TOOL_NAME\", \"arguments\": {...}}</tool_call>\n"
    out += "and nothing else after them. If no tool is needed, answer normally."
    return out
}

/// Returns (cleanedText, openAiToolCalls). `openAiToolCalls` is empty when none were found.
func appleExtractToolCalls(_ raw: String) -> (String, [[String: Any]]) {
    guard let regex = try? NSRegularExpression(pattern: "<tool_call>\\s*(.*?)\\s*</tool_call>", options: [.dotMatchesLineSeparators]) else {
        return (raw, [])
    }
    let ns = raw as NSString
    var calls: [[String: Any]] = []
    for m in regex.matches(in: raw, range: NSRange(location: 0, length: ns.length)) {
        let body = ns.substring(with: m.range(at: 1))
        guard let data = body.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let name = obj["name"] as? String else { continue }
        let args = obj["arguments"] ?? obj["parameters"] ?? [String: Any]()
        let argsStr: String
        if let s = args as? String {
            argsStr = s
        } else if let d = try? JSONSerialization.data(withJSONObject: args, options: [.sortedKeys]),
                  let s = String(data: d, encoding: .utf8) {
            argsStr = s
        } else {
            argsStr = "{}"
        }
        let id = "call_" + UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(24)
        calls.append(["id": id, "type": "function", "function": ["name": name, "arguments": argsStr]])
    }
    if calls.isEmpty { return (raw, []) }
    let cleaned = regex.stringByReplacingMatches(in: raw, range: NSRange(location: 0, length: ns.length), withTemplate: "")
    return (cleaned.trimmingCharacters(in: .whitespacesAndNewlines), calls)
}

// MARK: - Hayula Agents dashboard client

struct HayulaApprovalRequest: Equatable {
    var requestId: String
    var kind: String
    var detail: String
}

struct HayulaSnapshot: Equatable {
    var reachable: Bool = false
    var baseUrl: String = "http://127.0.0.1:5050"
    var message: String = "Not checked"
    var provider: String = ""
    var model: String = ""
    var version: String = ""
}

func extractAppleHayulaUrlAndToken(rawUrl: String, rawToken: String) -> (String, String) {
    var cleanUrl = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
    var cleanToken = rawToken.trimmingCharacters(in: .whitespacesAndNewlines)
    if let idx = cleanUrl.firstIndex(of: "#") {
        let hash = String(cleanUrl[cleanUrl.index(after: idx)...])
        cleanUrl = String(cleanUrl[..<idx]).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if cleanToken.isEmpty, let tokRange = hash.range(of: "token=") {
            cleanToken = String(hash[tokRange.upperBound...]).split(separator: "&").first.map(String.init) ?? ""
        }
    }
    if let tokRange = cleanToken.range(of: "#token=") {
        cleanToken = String(cleanToken[tokRange.upperBound...]).split(separator: "&").first.map(String.init) ?? ""
    } else if cleanToken.hasPrefix("token=") {
        cleanToken = String(cleanToken.dropFirst("token=".count)).split(separator: "&").first.map(String.init) ?? ""
    }
    return (cleanUrl, cleanToken)
}

/// Mutable counters for one streamed Hayula run. Events arrive sequentially from one NDJSON
/// stream, so a lock is only needed to satisfy Sendable checking.
private final class HayulaStreamProgress: @unchecked Sendable {
    private let lock = NSLock()
    private var _ttftMs: Int64 = 0
    private var _count = 0
    private var _emittedText = false
    var ttftMs: Int64 { get { lock.withLock { _ttftMs } } set { lock.withLock { _ttftMs = newValue } } }
    var count: Int { get { lock.withLock { _count } } set { lock.withLock { _count = newValue } } }
    var emittedText: Bool { get { lock.withLock { _emittedText } } set { lock.withLock { _emittedText = newValue } } }
}

/// Client for `hayula dashboard` (default http://127.0.0.1:5050). Bearer token stays in memory only.
final class HayulaAgentClient: Sendable {
    func normalize(_ raw: String) throws -> String {
        let (urlOnly, _) = extractAppleHayulaUrlAndToken(rawUrl: raw, rawToken: "")
        let candidate = (urlOnly.isEmpty ? "http://127.0.0.1:5050" : urlOnly).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let withScheme = (candidate.hasPrefix("http://") || candidate.hasPrefix("https://")) ? candidate : "http://\(candidate)"
        if withScheme.hasPrefix("http://") {
            let rest = String(withScheme.dropFirst("http://".count))
            let hostPort = rest.split(separator: "/").first.map(String.init) ?? ""
            let host = hostPort.split(separator: ":").first.map(String.init) ?? ""
            guard isAppleLoopbackOrPrivateLanHost(host) else {
                throw NSError(domain: "HayulaAgentClient", code: -2, userInfo: [NSLocalizedDescriptionKey: "Cleartext http:// is restricted to localhost or private LAN IPs; use https:// for remote hosts."])
            }
        }
        return withScheme
    }

    private func request(_ url: String, token: String, method: String = "GET", body: [String: Any]? = nil) throws -> URLRequest {
        guard let u = URL(string: url) else { throw URLError(.badURL) }
        var req = URLRequest(url: u)
        req.httpMethod = method
        req.timeoutInterval = 10
        let (_, t) = extractAppleHayulaUrlAndToken(rawUrl: "", rawToken: token)
        if !t.isEmpty { req.setValue("Bearer \(t)", forHTTPHeaderField: "Authorization") }
        if let body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        return req
    }

    func probe(rawUrl: String, token: String) async -> HayulaSnapshot {
        do {
            let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
            let base = try normalize(cleanUrl)
            let (statusData, resp) = try await URLSession.shared.data(for: request("\(base)/api/status", token: cleanToken))
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code == 403 { return HayulaSnapshot(reachable: false, baseUrl: base, message: "Host or token rejected (HTTP 403 — check --host <LAN_IP>)") }
            if code == 401 { return HayulaSnapshot(reachable: false, baseUrl: base, message: "Hayula rejected the token (HTTP 401)") }
            if !(200..<300).contains(code) { return HayulaSnapshot(reachable: false, baseUrl: base, message: "Hayula returned HTTP \(code)") }
            let statusObj = (try? JSONSerialization.jsonObject(with: statusData)) as? [String: Any] ?? [:]
            let ver = (statusObj["version"] as? String) ?? ""
            var snap = HayulaSnapshot(
                reachable: true,
                baseUrl: base,
                message: ver.isEmpty ? "Hayula dashboard online" : "Connected to Hayula v\(ver)",
                provider: (statusObj["provider"] as? String) ?? "",
                model: (statusObj["model"] as? String) ?? "",
                version: ver
            )
            if snap.model.isEmpty || snap.provider.isEmpty,
               let (d, r) = try? await URLSession.shared.data(for: request("\(base)/api/config", token: cleanToken)),
               (r as? HTTPURLResponse)?.statusCode == 200,
               let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] {
                let nested = (o["config"] as? [String: Any])?["model"] as? [String: Any]
                if snap.provider.isEmpty { snap.provider = (nested?["provider"] as? String) ?? (o["provider"] as? String) ?? "" }
                if snap.model.isEmpty { snap.model = (nested?["model"] as? String) ?? (o["model"] as? String) ?? "" }
            }
            return snap
        } catch {
            return HayulaSnapshot(reachable: false, baseUrl: rawUrl, message: "Hayula unreachable: \(error.localizedDescription)")
        }
    }

    func pushProvider(rawUrl: String, token: String, model: String) async throws {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
        let base = try normalize(cleanUrl)
        let (_, resp) = try await URLSession.shared.data(for: request("\(base)/api/config", token: cleanToken, method: "POST", body: ["provider": "ollama", "model": model]))
        if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NSError(domain: "HayulaAgentClient", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])
        }
    }

    func startRun(rawUrl: String, token: String, task: String, plan: Bool) async throws -> String {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
        let base = try normalize(cleanUrl)
        let (data, resp) = try await URLSession.shared.data(for: request("\(base)/api/runs", token: cleanToken, method: "POST", body: ["task": task, "plan": plan]))
        if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NSError(domain: "HayulaAgentClient", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])
        }
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], let id = o["run_id"] as? String else {
            throw NSError(domain: "HayulaAgentClient", code: -3, userInfo: [NSLocalizedDescriptionKey: "no run_id in response"])
        }
        return id
    }

    /// Streams NDJSON run events with structured type/object callback until the main run finishes.
    func followRun(
        rawUrl: String,
        token: String,
        runId: String,
        onEvent: @escaping @Sendable (String, String, HayulaApprovalRequest?) -> Void
    ) async throws {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
        let base = try normalize(cleanUrl)
        var req = try request("\(base)/api/runs/\(runId)/events?after=0&follow=1", token: cleanToken)
        req.timeoutInterval = 3600
        let (bytes, resp) = try await URLSession.shared.bytes(for: req)
        if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NSError(domain: "HayulaAgentClient", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])
        }
        for try await line in bytes.lines {
            let t = line.trimmingCharacters(in: .whitespaces)
            guard !t.isEmpty, let d = t.data(using: .utf8),
                  let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] else { continue }
            let type = (o["type"] as? String) ?? (o["event"] as? String) ?? "event"
            var approval: HayulaApprovalRequest? = nil
            let summary: String
            switch type {
            case "run_start":
                summary = "▶ Started: \(((o["task"] as? String) ?? "").prefix(300))"
            case "model_response":
                let text = (o["text"] as? String) ?? ""
                summary = text.isEmpty ? "🤖 Model invoked tool(s)" : "💬 \(text.prefix(400))"
            case "tool_call":
                let name = (o["name"] as? String) ?? "tool"
                summary = "🔧 \(name)"
            case "tool_result":
                let ok = (o["ok"] as? Bool) ?? true
                let preview = (o["preview"] as? String) ?? (o["content"] as? String) ?? ""
                summary = "\(ok ? "✓" : "❌") \((o["name"] as? String) ?? "tool"): \(preview.prefix(240))"
            case "approval_request":
                let reqId = (o["request_id"] as? String) ?? ""
                let kind = (o["kind"] as? String) ?? "action"
                let detail = (o["detail"] as? String) ?? ""
                approval = HayulaApprovalRequest(requestId: reqId, kind: kind, detail: detail)
                summary = "⚠ Approval needed [\(kind)]: \(detail.prefix(240))"
            case "approval_decision":
                let ok = (o["approved"] as? Bool) ?? false
                summary = "\(ok ? "✅ Approved" : "🚫 Declined") (\((o["request_id"] as? String) ?? ""))"
            case "error":
                let err = (o["error"] as? String) ?? (o["message"] as? String) ?? "error"
                summary = "❌ Error: \(err.prefix(300))"
            case "run_end":
                let status = (o["status"] as? String) ?? "done"
                let res = (o["result"] as? String) ?? ""
                summary = "🏁 Finished (\(status)): \(res.prefix(300))"
            default:
                let detail = (o["text"] as? String) ?? (o["detail"] as? String) ?? (o["result"] as? String) ?? (o["content"] as? String) ?? (o["message"] as? String) ?? ""
                summary = "[\(type)] \(detail.prefix(300))"
            }
            onEvent(type, summary, approval)
            let agent = o["agent"] as? String
            if type == "run_end" && (agent == nil || agent == "main") { break }
        }
    }

    func streamTaskAsChat(
        rawUrl: String,
        token: String,
        prompt: String,
        plan: Bool = false,
        onRunStarted: @escaping @Sendable (String) -> Void,
        onApproval: @escaping @Sendable (HayulaApprovalRequest?) -> Void
    ) -> AsyncStream<AppleGenerationEvent> {
        AsyncStream { continuation in
            let task = Task {
                let startMs = Int64(Date().timeIntervalSince1970 * 1000)
                let progress = HayulaStreamProgress()
                do {
                    let runId = try await startRun(rawUrl: rawUrl, token: token, task: prompt, plan: plan)
                    onRunStarted(runId)
                    try await followRun(rawUrl: rawUrl, token: token, runId: runId) { type, summary, approval in
                        if type == "approval_request" { onApproval(approval) }
                        if type == "approval_decision" { onApproval(nil) }
                        let piece: String?
                        switch type {
                        case "tool_call": piece = "\n> \(summary)\n"
                        case "approval_request": piece = "\n> \(summary) — use the Approve / Deny banner.\n"
                        case "model_response":
                            if summary.hasPrefix("💬 ") {
                                let clean = String(summary.dropFirst(2)).trimmingCharacters(in: .whitespaces)
                                piece = progress.emittedText ? "\n\n\(clean)" : clean
                                progress.emittedText = true
                            } else { piece = nil }
                        case "run_end":
                            if !progress.emittedText && summary.contains("): ") {
                                let after = summary.components(separatedBy: "): ").dropFirst().joined(separator: "): ")
                                piece = after.isEmpty ? nil : after
                                progress.emittedText = piece != nil
                            } else { piece = nil }
                        default: piece = nil
                        }
                        if let piece, !piece.isEmpty {
                            if progress.count == 0 { progress.ttftMs = Int64(Date().timeIntervalSince1970 * 1000) - startMs }
                            progress.count += 1
                            continuation.yield(.token(piece))
                        }
                    }
                    onApproval(nil)
                    let totalMs = Int64(Date().timeIntervalSince1970 * 1000) - startMs
                    continuation.yield(.completed(GenerationMetrics(promptTokens: 0, generatedTokens: progress.count, ttftMs: progress.ttftMs, totalMs: totalMs)))
                } catch is CancellationError {
                    onApproval(nil)
                } catch {
                    onApproval(nil)
                    continuation.yield(.failed("Hayula error: \(error.localizedDescription)"))
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    func answerApproval(rawUrl: String, token: String, runId: String, requestId: String, approve: Bool) async throws {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
        let base = try normalize(cleanUrl)
        let (_, resp) = try await URLSession.shared.data(for: request("\(base)/api/runs/\(runId)/approvals/\(requestId)", token: cleanToken, method: "POST", body: ["approve": approve]))
        if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw NSError(domain: "HayulaAgentClient", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])
        }
    }

    func cancelRun(rawUrl: String, token: String, runId: String) async {
        let (cleanUrl, cleanToken) = extractAppleHayulaUrlAndToken(rawUrl: rawUrl, rawToken: token)
        guard let base = try? normalize(cleanUrl),
              let req = try? request("\(base)/api/runs/\(runId)/cancel", token: cleanToken, method: "POST", body: [:]) else { return }
        _ = try? await URLSession.shared.data(for: req)
    }

    #if os(macOS)
    /// Merges provider/base_url/model into ~/hayula-agents/config.yaml (or $HAYULA_HOME). No secrets written.
    func writeHayulaConfig(baseUrlV1: String, model: String) throws -> URL {
        let env = ProcessInfo.processInfo.environment["HAYULA_HOME"]
        let dir = (env?.isEmpty == false)
            ? URL(fileURLWithPath: env!)
            : FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("hayula-agents")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = dir.appendingPathComponent("config.yaml")
        let old = ((try? String(contentsOf: file, encoding: .utf8)) ?? "").components(separatedBy: "\n")
        var rest: [String] = []
        var kept: [String] = []
        var inModel = false
        for l in old {
            if l.hasPrefix("model:") { inModel = true; continue }
            if inModel {
                if l.trimmingCharacters(in: .whitespaces).isEmpty || l.hasPrefix(" ") || l.hasPrefix("\t") {
                    let t = l.trimmingCharacters(in: .whitespaces)
                    if t.hasPrefix("provider:") || t.hasPrefix("base_url:") || t.hasPrefix("model:") { continue }
                    if !t.isEmpty { kept.append(l) }
                    continue
                }
                inModel = false
            }
            rest.append(l)
        }
        let safeModel = model.replacingOccurrences(of: "\"", with: "")
        let block = ["model:", "  provider: ollama", "  base_url: \(baseUrlV1)", "  model: \"\(safeModel)\""] + kept
        let text = (block + rest).joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines) + "\n"
        try text.write(to: file, atomically: true, encoding: .utf8)
        return file
    }
    #endif
}
