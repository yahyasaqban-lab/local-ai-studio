import XCTest
@testable import Local_AI_Studio

/// Serves canned responses for 127.0.0.1:5999 so HayulaAgentClient can be tested without a dashboard.
final class FakeHayulaProtocol: URLProtocol {
    nonisolated(unsafe) static var routes: [String: (Int, String)] = [:]
    nonisolated(unsafe) static var seen: [URLRequest] = []

    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 5999 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        var req = request
        if req.httpBody == nil, let stream = req.httpBodyStream {
            stream.open(); var data = Data(); let buf = UnsafeMutablePointer<UInt8>.allocate(capacity: 4096)
            while stream.hasBytesAvailable { let n = stream.read(buf, maxLength: 4096); if n <= 0 { break }; data.append(buf, count: n) }
            buf.deallocate(); stream.close(); req.httpBody = data
        }
        Self.seen.append(req)
        let path = request.url?.path ?? ""
        // Longest matching prefix wins, so "/api/runs" never shadows "/api/runs/{id}/events".
        let (code, body) = Self.routes
            .filter { path.hasPrefix($0.key) }
            .max(by: { $0.key.count < $1.key.count })?.value ?? (404, "")
        let resp = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

final class HayulaClientTests: XCTestCase {
    private let base = "http://127.0.0.1:5999"
    private let client = HayulaAgentClient()

    override func setUp() {
        FakeHayulaProtocol.routes = [:]
        FakeHayulaProtocol.seen = []
        URLProtocol.registerClass(FakeHayulaProtocol.self)
    }

    override func tearDown() { URLProtocol.unregisterClass(FakeHayulaProtocol.self) }

    func testProbeReadsStatusAndNestedConfig() async {
        FakeHayulaProtocol.routes = [
            "/api/status": (200, #"{"version":"3.0.1"}"#),
            "/api/config": (200, #"{"config":{"model":{"provider":"ollama","model":"qwen2.5"}}}"#),
        ]
        let snap = await client.probe(rawUrl: "\(base)/#token=secret-1", token: "")
        XCTAssertTrue(snap.reachable, snap.message)
        XCTAssertEqual(snap.version, "3.0.1")
        XCTAssertEqual(snap.provider, "ollama")
        XCTAssertEqual(snap.model, "qwen2.5")
        XCTAssertTrue(FakeHayulaProtocol.seen.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer secret-1" })
    }

    func testProbeReportsRejectedToken() async {
        FakeHayulaProtocol.routes = ["/api/status": (401, "")]
        let snap = await client.probe(rawUrl: base, token: "bad")
        XCTAssertFalse(snap.reachable)
        XCTAssertTrue(snap.message.contains("401"), snap.message)
    }

    func testCleartextToPublicHostIsRefused() async {
        let snap = await client.probe(rawUrl: "http://8.8.8.8:5999", token: "t")
        XCTAssertFalse(snap.reachable)
        XCTAssertTrue(FakeHayulaProtocol.seen.isEmpty)
    }

    func testStreamTaskAsChatStreamsTextAndApprovals() async {
        let ndjson = [
            #"{"type":"run_start","task":"hi"}"#,
            #"{"type":"tool_call","name":"shell"}"#,
            #"{"type":"approval_request","request_id":"r1","kind":"shell","detail":"rm \"x\""}"#,
            #"{"type":"approval_decision","request_id":"r1","approved":true}"#,
            #"{"type":"model_response","text":"مرحبا! Done."}"#,
            #"{"type":"run_end","agent":"main","status":"done","result":"Done."}"#,
            #"{"type":"model_response","text":"after end - must be ignored"}"#,
        ].joined(separator: "\n")
        FakeHayulaProtocol.routes = [
            "/api/runs/run-7/events": (200, ndjson),
            "/api/runs": (200, #"{"run_id":"run-7"}"#),
        ]
        final class Box: @unchecked Sendable { var runId: String?; var approvals: [HayulaApprovalRequest?] = [] }
        let box = Box()
        var text = ""
        var completed = false
        for await event in client.streamTaskAsChat(
            rawUrl: base, token: "t", prompt: "hi",
            onRunStarted: { box.runId = $0 },
            onApproval: { box.approvals.append($0) }
        ) {
            switch event {
            case let .token(piece): text += piece
            case .completed: completed = true
            case let .failed(msg): XCTFail(msg)
            }
        }
        XCTAssertEqual(box.runId, "run-7")
        XCTAssertTrue(text.contains("shell"), text)
        XCTAssertTrue(text.contains("مرحبا! Done."), text)
        XCTAssertFalse(text.contains("must be ignored"), text)
        XCTAssertTrue(completed)
        XCTAssertEqual(box.approvals.first??.detail, #"rm "x""#)
        XCTAssertNil(box.approvals.last ?? nil)
    }

    func testAnswerApprovalPostsDecision() async throws {
        FakeHayulaProtocol.routes = ["/api/runs/run-7/approvals/r1": (200, "{}")]
        try await client.answerApproval(rawUrl: base, token: "t", runId: "run-7", requestId: "r1", approve: true)
        let req = try XCTUnwrap(FakeHayulaProtocol.seen.first)
        XCTAssertEqual(req.httpMethod, "POST")
        XCTAssertTrue(String(data: req.httpBody ?? Data(), encoding: .utf8)?.contains("true") ?? false)
    }
}
