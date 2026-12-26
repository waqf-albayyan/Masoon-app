import Foundation
import MasoonCurriculum
import MasoonDomain
import XCTest

final class SyntheticPlanTests: XCTestCase {
    func testSyntheticFixtureProducesDeterministicTaskStream() throws {
        let fixtures = try XCTUnwrap(Bundle.module.url(forResource: "Fixtures", withExtension: nil))
        let directory = fixtures.appendingPathComponent("synthetic-plan")
        func read(_ relativePath: String) throws -> [UInt8] {
            [UInt8](try Data(contentsOf: directory.appendingPathComponent(relativePath)))
        }

        let input = try read("input.json")
        let (curriculum, kind, content) = try FixtureInput.referencedPaths(inputBytes: input)
        XCTAssertEqual(kind, "quran")
        let fixture = try FixtureInput(
            inputBytes: input,
            curriculumBytes: read(curriculum),
            contentBytes: read(content)
        )

        let compiled = fixture.context.curriculum
        XCTAssertEqual(compiled.sessionTitle(id: "daily", arabic: true), "تدريب")
        XCTAssertEqual(compiled.sessionTitle(id: "daily", arabic: false), "Practice")
        let text = String(decoding: try read(curriculum), as: UTF8.self)
        let mixed = text.replacingOccurrences(of: #""quran""#, with: #""quran", "poem""#)
        let legacy = try CurriculumLoader.load(json: JSONParser.parse(mixed))
        XCTAssertEqual(legacy.corpora, ["quran"])
        let foreign = text.replacingOccurrences(of: "quran", with: "poem")
        XCTAssertThrowsError(try CurriculumLoader.load(json: JSONParser.parse(foreign)))
        let badInput = String(decoding: input, as: UTF8.self).replacingOccurrences(of: "quran", with: "poem")
        XCTAssertThrowsError(try FixtureInput.referencedPaths(inputBytes: Array(badInput.utf8)))

        let result = try Engine.generate(context: fixture.context, window: fixture.window)
        let task = try XCTUnwrap(result.tasks.first)
        XCTAssertEqual(result.tasks.count, 1)
        XCTAssertEqual(task.originRuleId, "learn")
        XCTAssertEqual(task.content, [CanonicalRange(surah: 1, ayahStart: 1, ayahEnd: 2)!])
        let stream = try fixture.run()
        XCTAssertEqual(stream, StreamSerializer.serialize(result))
        XCTAssertEqual(try fixture.run(), stream)
        XCTAssertTrue(stream.contains("\n#STATE|"))
    }
}
