import XCTest
@testable import MasoonDomain

final class ReplayCompatibilityTests: XCTestCase {
    private let today = LocalDate(iso: "2026-07-12")!

    private func event(_ seq: Int64, _ type: String, _ payload: JSONValue, version: Int = 1) -> PlanEvent {
        PlanEvent(eventId: "e\(seq)", type: type, serverSeq: nil, deviceId: "d", clientSeq: seq,
                  occurredAtLocal: "2026-07-12T23:30:00-07:00", schemaVersion: version, payload: payload)
    }

    func testOnlyLaterServerCompletionReleasesDatedReview() {
        let payload = JSONValue.object(["task_uid": .string("t"), "date": .string("2026-07-12")])
        func server(_ seq: Int64, _ type: String) -> PlanEvent {
            PlanEvent(eventId: "s\(seq)", type: type, serverSeq: seq, deviceId: "d", clientSeq: seq,
                      occurredAtLocal: "2026-07-12T23:30:00-07:00", payload: payload)
        }
        let history = [server(2, "task.completion_pending"), event(3, "task.completed", payload)]
        XCTAssertNil(EventFold.fold(history).completions["t"])
        XCTAssertEqual(EventFold.outstandingReviews(history + [server(1, "task.completed")]), ["s2": "t"])
        let resolved = history + [server(4, "task.completed")]
        XCTAssertTrue(EventFold.outstandingReviews(resolved).isEmpty)
        XCTAssertNotNil(EventFold.fold(resolved).completions["t"])
    }

    func testListenerProvenanceAndLastLiveCompletion() throws {
        let evidence = TasmeeAttestation(musammiName: "Listener", time: "06:40", score: 0, mistakeCount: 0).evidenceJSON()
        let pass = event(1, "task.completed", .object(["task_uid": .string("t"), "evidence": evidence]))
        let fold = EventFold.fold([pass])
        let record = try XCTUnwrap(fold.completions["t"])
        XCTAssertTrue(record.verifiedForAdvancement)
        XCTAssertEqual(record.verificationSource, .namedListener)
        XCTAssertFalse(record.staffVerified)
        XCTAssertEqual(TaskStatusDerivation.status(taskUid: "t", date: today, today: today, folded: fold), .completed)
        let plain = event(2, "task.completed", .object(["task_uid": .string("t")]))
        let undo = event(3, "task.uncompleted", .object(["task_uid": .string("t")]))
        XCTAssertFalse(try XCTUnwrap(EventFold.fold([plain, pass, pass]).completions["t"]).verifiedForAdvancement)
        XCTAssertNil(EventFold.fold([undo, pass]).completions["t"])
        for (key, value) in ["kind": JSONValue.string("self_check"), "musammi_name": .string(" "),
                             "verified": .bool(false), "time": .string("24:00"), "score": .number("101"),
                             "mistake_count": .number("-1")] {
            var fields = try XCTUnwrap(evidence.objectValue)
            fields[key] = value
            let bad = event(1, "task.completed", .object(["task_uid": .string("t"), "evidence": .object(fields)]))
            XCTAssertFalse(try XCTUnwrap(EventFold.fold([bad]).completions["t"]).verifiedForAdvancement)
        }
    }

    func testOpaqueAndMalformedSwitchKeepStateIntact() throws {
        let future = event(1, "task.completed", .object(["task_uid": .string("t")]), version: 2)
        let bad = event(2, "plan.curriculum_upgraded", try JSONParser.parse(
            #"{"slug":" ","effective_from":"2026-07-13","policy_patch":{"takrar_count":7}}"#))
        let fold = EventFold.fold([future, bad])
        XCTAssertTrue(fold.completions.isEmpty && fold.policyTimeline.isEmpty && fold.curriculumTimeline.isEmpty)
        XCTAssertEqual(fold.diagnostics.map(\.code), [.unsupportedVersion, .malformedSwitch])
    }

    func testUnknownEnvelopeAndPatchFieldsSurviveReplay() throws {
        let raw = try JSONParser.parse(#"""
            {"event_id":"e","device_id":"d","client_seq":1,"type":"plan.paused","schema_version":2,
             "occurred_at_local":"2026-07-12T23:30:00-07:00","future_field":true,"payload":["future"]}
            """#)
        let future = try XCTUnwrap(PlanEvent(json: raw))
        XCTAssertEqual(future.opaqueEvent, raw)
        let change = event(2, "plan.policy_changed", try JSONParser.parse(
            #"{"effective_from":"2026-07-13","patch":{"future_setting":true,"takrar_count":7}}"#))
        let fold = EventFold.fold([future, change])
        XCTAssertTrue(fold.pauseSpans.isEmpty)
        XCTAssertEqual(fold.diagnostics.map(\.code), [.unsupportedVersion, .unknownPatchKey])
        XCTAssertEqual(fold.policyTimeline.first?.patch, change.payload["patch"])
    }

    func testPauseAliasAndConflicts() {
        let tomorrow = JSONValue.string("2026-07-13")
        let pause = event(1, "plan.paused", .object(["from": tomorrow]))
        let resume = event(3, "plan.resumed", .object(["anchor": .string("2026-07-14")]))
        let fold = EventFold.fold([resume, pause, event(2, "plan.paused", .object(["effective_from": tomorrow]))])
        XCTAssertFalse(fold.isPaused(on: today))
        XCTAssertTrue(fold.isPaused(on: LocalDate(iso: "2026-07-13")!))
        XCTAssertFalse(fold.isPaused(on: LocalDate(iso: "2026-07-14")!))
        let conflict = event(1, "plan.paused", .object(["from": tomorrow, "effective_from": .string("2026-07-12")]))
        XCTAssertTrue(EventFold.fold([conflict]).pauseSpans.isEmpty)
    }
}
