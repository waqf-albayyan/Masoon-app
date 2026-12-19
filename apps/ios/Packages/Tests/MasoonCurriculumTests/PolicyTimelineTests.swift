import MasoonDomain
@testable import MasoonCurriculum
import XCTest

final class PolicyTimelineTests: XCTestCase {
    func testLookaheadAndRetroactiveChangesMatchFullFoldAtEveryBoundary() throws {
        let base = try PlanPolicy(json: JSONParser.parse(#"{"new_amount":{"unit":"ayah","value":"2"}}"#))
        func patch(_ day: Int?, _ json: String) throws -> FoldedEvents.PolicyPatch {
            .init(effectiveFrom: day.map { LocalDate(dayNumber: $0) },
                  patch: try JSONParser.parse(json), isOverride: day == nil)
        }
        let changes = try [
            patch(4, #"{"listening_count":4,"variable_overrides":{"x":1}}"#),
            patch(nil, #"{"listening_count":1}"#),
            patch(1, #"{"variable_overrides":null}"#),
            patch(2, #"{"listening_count":2,"variable_overrides":{"y":2}}"#),
            patch(2, #"{"listening_count":3}"#),
        ]
        let timeline = PolicyTimeline(base: base, patches: changes)
        for day in [0, 4, 1, 2, 3, 8, 2, 0] {
            let date = LocalDate(dayNumber: day)
            let expected = changes.filter { $0.isEffective(on: date) }
                .reduce(base) { $0.applying(patch: $1.patch) }
            XCTAssertEqual(timeline.policy(on: date), expected)
        }
    }
}
