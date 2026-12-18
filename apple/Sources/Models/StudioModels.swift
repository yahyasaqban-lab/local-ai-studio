import Foundation

enum ChatRole: String, Codable {
    case system
    case user
    case assistant
}

enum StructuredOutputMode: String, Codable, CaseIterable, Identifiable {
    case none = "Off"
    case jsonObject = "JSON"
    case customGbnf = "GBNF"
    var id: String { rawValue }
}

enum BuiltInGrammars {
    static let jsonObjectGbnf = """
    root   ::= object
    value  ::= object | array | string | number | ("true" | "false" | "null") ws

    object ::=
      "{" ws (
                string ":" ws value
        ("," ws string ":" ws value)*
      )? "}" ws

    array  ::=
      "[" ws (
                value
        ("," ws value)*
      )? "]" ws

    string ::=
      "\\"" (
        [^"\\\\\\x7F\\x00-\\x1F] |
        "\\\\" (["\\\\/bfnrt] | "u" [0-9a-fA-F]{4})
      )* "\\"" ws

    number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9] [1-9]{0,15})? ws
    ws ::= | " " | "\\n" [ \\t]{0,20}
    """

    static let keyValueListGbnf = """
    root ::= line+
    line ::= key ": " value "\\n"
    key  ::= [A-Za-z][A-Za-z0-9 _-]{1,30}
    value ::= [^\\n]{1,160}
    """

    static let yesNoGbnf = """
    root ::= ("yes" | "no")
    """
}

struct GenerationMetrics: Codable, Equatable {
    var promptTokens: Int = 0
    var generatedTokens: Int = 0
    var ttftMs: Int64 = 0
    var totalMs: Int64 = 0

    var tokensPerSecond: Double {
        let decodeMs = max(1, totalMs - ttftMs)
        guard generatedTokens > 0 else { return 0 }
        return Double(generatedTokens) * 1000.0 / Double(decodeMs)
    }
}

struct ChatMessage: Identifiable, Codable, Equatable {
    var id: UUID = UUID()
    var role: ChatRole
    var content: String
    var timestamp: Date = Date()
    var metrics: GenerationMetrics?
    /// Absolute paths of attached images (copied into app storage). Optional so older sessions still decode.
    var images: [String]?

    var imagePaths: [String] { images ?? [] }
}

struct RunSettings: Codable, Equatable {
    var temperature: Double = 0.7
    var topP: Double = 0.9
    var topK: Int = 40
    var minP: Double = 0.05
    var repeatPenalty: Double = 1.1
    var maxTokens: Int = 1024
    var contextLength: Int = 4096
    var threads: Int = max(2, min(6, ProcessInfo.processInfo.processorCount / 2))
    var gpuLayers: Int = -1 // Metal GPU acceleration by default on iPhone, iPad, and Mac
    var seed: Int = -1
    var stopSequences: [String] = []
    var structuredOutputMode: StructuredOutputMode = .none
    var customGrammar: String = ""

    func resolvedGrammar() -> String {
        switch structuredOutputMode {
        case .none: return ""
        case .jsonObject: return BuiltInGrammars.jsonObjectGbnf
        case .customGbnf: return customGrammar.trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }
}

struct ChatSession: Identifiable, Codable, Equatable {
    var id: UUID = UUID()
    var title: String = "New Prompt"
    var systemInstruction: String = "You are a helpful, concise AI assistant running locally on Apple Silicon."
    var messages: [ChatMessage] = []
    var settings: RunSettings = RunSettings()
    var updatedAt: Date = Date()

    func exportMarkdown() -> String {
        var lines = ["# \(title)", ""]
        if !systemInstruction.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            lines += ["## System Instructions", "", systemInstruction, ""]
        }
        lines += ["## Conversation", ""]
        for msg in messages {
            lines += [msg.role == .user ? "### User" : "### Model", "", msg.content, ""]
        }
        return lines.joined(separator: "\n")
    }

    func exportJson() -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(self), let str = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return str
    }
}

enum ModelSource: String, Codable {
    case huggingFace
    case localImport
}

struct LocalModel: Identifiable, Codable, Equatable {
    var id: UUID = UUID()
    var name: String
    var fileName: String
    var filePath: String
    var sizeBytes: Int64
    var source: ModelSource
    var repoId: String?
    var quantization: String?
    var addedAt: Date = Date()
    var isPinned: Bool = false
    var sortIndex: Int = 0
    /// Vision projector (mmproj GGUF) that gives this model image input, if any.
    var mmprojPath: String?
}

/// Vision projector files ship next to models as `mmproj-*.gguf`; they are not chat models.
func isProjectorFileName(_ name: String) -> Bool {
    name.range(of: "mmproj", options: .caseInsensitive) != nil
}

struct NativeModelInfo: Codable, Equatable {
    var description: String = ""
    var sizeBytes: Int64 = 0
    var paramCount: Int64 = 0
    var trainContext: Int = 0
    var activeContext: Int = 0
    var hasChatTemplate: Bool = false
    var supportsVision: Bool = false
    var llamaVersion: String = ""

    enum CodingKeys: String, CodingKey {
        case description, sizeBytes, paramCount, trainContext, activeContext, hasChatTemplate, supportsVision, llamaVersion
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        sizeBytes = try c.decodeIfPresent(Int64.self, forKey: .sizeBytes) ?? 0
        paramCount = try c.decodeIfPresent(Int64.self, forKey: .paramCount) ?? 0
        trainContext = try c.decodeIfPresent(Int.self, forKey: .trainContext) ?? 0
        activeContext = try c.decodeIfPresent(Int.self, forKey: .activeContext) ?? 0
        hasChatTemplate = try c.decodeIfPresent(Bool.self, forKey: .hasChatTemplate) ?? false
        supportsVision = try c.decodeIfPresent(Bool.self, forKey: .supportsVision) ?? false
        llamaVersion = try c.decodeIfPresent(String.self, forKey: .llamaVersion) ?? ""
    }
}

enum RamFit {
    case comfortable
    case tight
    case tooLarge
}

enum ModelAvailability: String {
    case recommended = "Ready to Run"
    case tight = "Tight RAM"
    case insufficientRam = "Exceeds RAM"

    var rank: Int {
        switch self {
        case .recommended: return 0
        case .tight: return 1
        case .insufficientRam: return 2
        }
    }
}

enum ModelSortOrder: String, CaseIterable, Identifiable {
    case custom = "My Order"
    case bestFit = "Best for Device"
    case smallest = "Smallest"
    case largest = "Largest"
    case name = "Name A–Z"
    var id: String { rawValue }
}

struct ModelCompatibility {
    let availability: ModelAvailability
    let estimatedRamBytes: Int64
    let speedTier: String
    let detail: String

    var isRunnable: Bool {
        availability == .recommended || availability == .tight
    }
}

struct AppleDeviceSpecs {
    let totalRamBytes: UInt64
    let cpuCores: Int

    static func current() -> AppleDeviceSpecs {
        AppleDeviceSpecs(
            totalRamBytes: ProcessInfo.processInfo.physicalMemory,
            cpuCores: max(1, ProcessInfo.processInfo.processorCount)
        )
    }

    func effectiveRamBytes(overrideGb: Int?) -> Int64 {
        if let gb = overrideGb {
            return Int64(gb) * 1024 * 1024 * 1024
        }
        return Int64(totalRamBytes)
    }

    func evaluateCompatibility(
        modelBytes: Int64,
        contextLength: Int = 4096,
        ramOverrideGb: Int? = nil
    ) -> ModelCompatibility {
        let targetRam = effectiveRamBytes(overrideGb: ramOverrideGb)
        let kvEstimate = Int64(contextLength) * 90 * 1024
        let estimatedRam = Int64(Double(modelBytes) * 1.22) + kvEstimate

        let speedTier: String = {
            if modelBytes <= 1_200_000_000 { return "Very Fast" }
            if modelBytes <= 2_600_000_000 { return "Fast" }
            if modelBytes <= 5_500_000_000 { return "Balanced" }
            return "Heavy"
        }()

        #if os(iOS)
        let comfortableRatio = 0.45
        let tightRatio = 0.62
        #else
        let comfortableRatio = 0.60
        let tightRatio = 0.78
        #endif

        let availability: ModelAvailability
        if Double(estimatedRam) <= Double(targetRam) * comfortableRatio {
            availability = .recommended
        } else if Double(estimatedRam) <= Double(targetRam) * tightRatio {
            availability = .tight
        } else {
            availability = .insufficientRam
        }

        let detail: String
        switch availability {
        case .recommended:
            detail = "Est. \(formatByteCount(estimatedRam)) RAM • \(speedTier) on \(formatByteCount(targetRam))"
        case .tight:
            detail = "Est. \(formatByteCount(estimatedRam)) RAM • Tight fit, lower ctx if needed"
        case .insufficientRam:
            detail = "Est. \(formatByteCount(estimatedRam)) RAM • Exceeds \(formatByteCount(targetRam)) limit"
        }

        return ModelCompatibility(
            availability: availability,
            estimatedRamBytes: estimatedRam,
            speedTier: speedTier,
            detail: detail
        )
    }

    func estimateFit(modelBytes: Int64) -> RamFit {
        switch evaluateCompatibility(modelBytes: modelBytes).availability {
        case .recommended: return .comfortable
        case .tight: return .tight
        case .insufficientRam: return .tooLarge
        }
    }
}

struct HfModelRepo: Identifiable, Equatable {
    var id: String { repoId }
    let repoId: String
    let downloads: Int
    let likes: Int
}

struct HfGgufFile: Identifiable, Equatable {
    var id: String { "\(repoId)/\(fileName)" }
    let repoId: String
    let fileName: String
    let sizeBytes: Int64
    let downloadUrl: URL
    let quantization: String?

    var isProjector: Bool { isProjectorFileName(fileName) }
}

struct CuratedModel: Identifiable {
    var id: String { "\(repoId)/\(fileName)" }
    let displayName: String
    let repoId: String
    let fileName: String
    let approxSizeLabel: String
    let approxSizeBytes: Int64
    let quantization: String
    let summary: String
    let minRamGb: Int

    var downloadUrl: URL {
        URL(string: "https://huggingface.co/\(repoId)/resolve/main/\(fileName)?download=true")!
    }
}

struct DownloadProgressItem: Identifiable {
    let id: String
    let displayName: String
    var bytesDownloaded: Int64
    var totalBytes: Int64

    var fraction: Double {
        guard totalBytes > 0 else { return 0 }
        return min(1.0, max(0.0, Double(bytesDownloaded) / Double(totalBytes)))
    }
}

func formatByteCount(_ bytes: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: max(0, bytes), countStyle: .file)
}

func extractQuantTag(from fileName: String) -> String? {
    let pattern = #"(?i)(IQ[1-4]_[A-Z0-9_]+|Q[2-8]_[0-9A-Z_]+|F16|BF16|FP16)"#
    guard let regex = try? NSRegularExpression(pattern: pattern),
          let match = regex.firstMatch(in: fileName, range: NSRange(fileName.startIndex..., in: fileName)),
          let range = Range(match.range, in: fileName) else {
        return nil
    }
    return String(fileName[range]).uppercased()
}
