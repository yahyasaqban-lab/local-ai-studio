import XCTest
@testable import Local_AI_Studio

final class AgentHelpersTests: XCTestCase {
    func testHayulaUrlAndTokenExtraction() {
        let (u1, t1) = extractAppleHayulaUrlAndToken(rawUrl: "http://127.0.0.1:5050/#token=abc123", rawToken: "")
        XCTAssertEqual(u1, "http://127.0.0.1:5050")
        XCTAssertEqual(t1, "abc123")

        let (_, t2) = extractAppleHayulaUrlAndToken(rawUrl: "http://192.168.1.25:5050", rawToken: "http://192.168.1.25:5050/#token=xyz789&foo=1")
        XCTAssertEqual(t2, "xyz789")

        let (_, t3) = extractAppleHayulaUrlAndToken(rawUrl: "", rawToken: "token=plain")
        XCTAssertEqual(t3, "plain")
    }

    func testHostChecksAllowOnlyLoopbackAndPrivateLan() {
        for host in ["localhost", "127.0.0.1", "192.168.1.42", "10.0.0.15", "172.20.5.9"] {
            XCTAssertTrue(isAppleLoopbackOrPrivateLanHost(host), host)
        }
        for host in ["8.8.8.8", "example.com", "172.32.0.1"] {
            XCTAssertFalse(isAppleLoopbackOrPrivateLanHost(host), host)
        }
    }

    func testToolCallExtraction() {
        let raw = #"Let me check. <tool_call>{"name":"read_file","arguments":{"path":"a.txt"}}</tool_call>"#
        let (text, calls) = appleExtractToolCalls(raw)
        XCTAssertFalse(text.contains("<tool_call>"))
        XCTAssertEqual(calls.count, 1)
        let fn = calls.first?["function"] as? [String: Any]
        XCTAssertEqual(fn?["name"] as? String, "read_file")
        XCTAssertTrue((fn?["arguments"] as? String ?? "").contains("a.txt"))
    }

    func testToolPromptMentionsEveryTool() {
        let prompt = appleBuildToolPromptSection([
            ["type": "function", "function": ["name": "read_file", "description": "Read a file"]],
            ["type": "function", "function": ["name": "shell", "description": "Run a command"]],
        ])
        XCTAssertTrue(prompt.contains("read_file"))
        XCTAssertTrue(prompt.contains("shell"))
    }
}

final class SecretStoreTests: XCTestCase {
    private let store = KeychainSecretStore(service: "com.localaistudio.apple.tests")

    override func tearDown() {
        for key in SecretKey.allCases { store.set(key, "") }
    }

    func testKeychainSetUpdateDelete() {
        XCTAssertTrue(store.set(.hayula, "  tok-مرحبا-123 "))
        XCTAssertEqual(store.get(.hayula), "tok-مرحبا-123")
        XCTAssertTrue(store.set(.hayula, "tok-2"))
        XCTAssertEqual(store.get(.hayula), "tok-2")
        XCTAssertTrue(store.set(.hayula, ""))
        XCTAssertEqual(store.get(.hayula), "")
        XCTAssertTrue(store.set(.hayula, ""), "deleting a missing item succeeds")
    }

    func testAgentSettingsRoundTrip() throws {
        let suite = "com.localaistudio.apple.tests.settings"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertEqual(AgentSettings.load(from: defaults), AgentSettings())
        var s = AgentSettings()
        s.hayulaUrl = "http://10.0.0.5:5050"
        s.providerPort = 1234
        s.providerAllowLan = true
        s.save(to: defaults)
        XCTAssertEqual(AgentSettings.load(from: defaults), s)
    }
}
