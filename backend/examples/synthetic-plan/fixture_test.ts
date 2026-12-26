import { runFixture } from "../../engine/fixture_runner.ts";
import curriculum from "./curriculum.json" with { type: "json" };
import { loadCurriculum } from "../../engine/dsl.ts";
import { assertEquals, assertThrows } from "../../engine/test_assertions.ts";
import reference from "./quran-ref.json" with { type: "json" };

const fixtureDir = new URL(".", import.meta.url);
const fixturePath = decodeURIComponent(fixtureDir.pathname);

Deno.test("the example schedules new memorization and reviews, then completes", () => {
  const stream = runFixture(fixturePath);
  const lines = stream.trimEnd().split("\n");
  const state = lines.pop();
  assertEquals(
    lines.map((line) => {
      const [date, , , , type, , content] = line.split("|");
      return [date, type, content];
    }),
    [
      ["2028-05-01", "new_hifz", "1:1-2"],
      ["2028-05-02", "murajaah", "1:1-2"],
      ["2028-05-02", "new_hifz", "1:3-4"],
      ["2028-05-03", "murajaah", "1:3-4"],
      ["2028-05-03", "new_hifz", "1:5-6"],
    ],
  );
  assertEquals(
    state,
    "#STATE|cursor=-|juz_done=1|cycle_weeks=0|debt_new=0|status=completed",
  );
  assertEquals(runFixture(fixturePath), stream);
});

Deno.test("the synthetic index has six slots per row and ten per first page", async () => {
  const bytes = await Deno.readFile(new URL("quran-ref.json", fixtureDir));
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  const hex = Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
  assertEquals(hex, "1baf855d5b094cd0314b96501374137018de15d31a086c3befc7298802a191ac");
  assertEquals(reference.surah_ayah_counts, Array(114).fill(6));
  assertEquals(reference.page_starts, [[1, 1, 1], [2, 2, 5]]);
  assertEquals(reference.juz_starts, [[1, 1, 1], [2, 2, 1]]);
  assertEquals(reference.rub_starts, reference.juz_starts);
});

Deno.test("legacy mixed definitions keep their Quran plan without rewriting the source", () => {
  const definition = (corpora: string[]) => ({
    ...curriculum, meta: { ...curriculum.meta, corpora },
  });
  const mixed = definition(["quran", "poem"]);
  assertEquals(loadCurriculum(mixed).meta.corpora, ["quran"]);
  assertEquals(mixed.meta.corpora, ["quran", "poem"]);
  for (const kinds of [[], ["poem"], ["quran", "unknown"]]) {
    assertThrows(() => loadCurriculum(definition(kinds)), "unsupported curriculum corpus");
  }
});
