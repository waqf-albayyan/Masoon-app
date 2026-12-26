import input from "../examples/synthetic-plan/input.json" with { type: "json" };
import curriculum from "../examples/synthetic-plan/curriculum.json" with { type: "json" };
import quran from "../examples/synthetic-plan/quran-ref.json" with { type: "json" };
import { loadCurriculum } from "./dsl.ts";
import { foldEvents, policyAt } from "./fold.ts";
import { generate, type PlanGenerationContext } from "./generator.ts";
import { loadQuranIndex } from "./quran_index.ts";
import { assert, assertEquals } from "./test_assertions.ts";
import { formatLocalDate, parseLocalDate, type PlanEvent, type PlanPolicy } from "./types.ts";

const anchor = parseLocalDate(input.calendar.anchor_date);
const date = (offset: number) => formatLocalDate(anchor + offset);
function change(seq: number, offset: number, patch: Record<string, unknown>): PlanEvent {
  return {
    type: "plan.policy_changed",
    event_id: `00000000-0000-4000-8000-${String(seq).padStart(12, "0")}`,
    schema_version: 1,
    device_id: input.plan_id,
    client_seq: seq,
    occurred_at_local: date(0) + "T12:00:00Z",
    payload: { effective_from: date(offset), patch },
  };
}

function context(events: PlanEvent[]): PlanGenerationContext {
  return {
    ...input,
    curriculum: loadCurriculum(curriculum),
    quran: loadQuranIndex(quran),
    policy: input.policy as PlanPolicy,
    event_log: events,
  };
}

Deno.test("a narrow window does not reapply each patch on every simulated day", () => {
  let reads = 0;
  const events = Array.from({ length: 1000 }, (_, i) =>
    change(i + 1, i, {
      get listening_count() {
        reads++;
        return 1 + i % 2;
      },
    }));
  const result = generate({ ...context(events), today: date(1459) }, { from: date(1453), to: date(1459) });
  assert(result.tasks.length > 0);
  assert(reads > 0 && reads <= events.length, `read ${reads} values for ${events.length} patches`);
});

Deno.test("backdated replacements collapse the later boundaries that they supersede", () => {
  let reads = 0;
  const events = Array.from({ length: 1000 }, (_, i) =>
    change(i + 1, 999 - i, {
      get listening_count() {
        reads++;
        return 1 + i % 2;
      },
    }));
  const ctx = { ...context(events), today: date(999) };
  const expected = generate({ ...ctx, event_log: [change(1000, 0, { listening_count: 2 })] }, {
    from: date(0),
    to: date(999),
  });
  assertEquals(generate(ctx, { from: date(0), to: date(999) }), expected);
  assert(reads > 0 && reads <= 2 * events.length, `read ${reads} values for ${events.length} backdated patches`);
});

Deno.test("retroactive and tied patches preserve fold order, dictionary clears and fresh replay", () => {
  const pace = (value: number) => ({ unit: "ayah", value: String(value) });
  const events = [
    change(1, 2, { new_amount: pace(3), evidence_policy: { murajaah: { timer: { min_seconds: 10 } } } }),
    change(2, 0, { new_amount: pace(1), evidence_policy: null }),
    change(3, 1, { new_amount: pace(3) }),
    change(4, 1, { new_amount: pace(2), evidence_policy: { new_hifz: { timer: { min_seconds: 20 } } } }),
    { ...change(5, 0, { new_amount: pace(4) }), superseded_by: "replacement" },
    { ...change(6, 0, {}), type: "override.applied", payload: { patch: { takrar_count: 3 } } },
  ].reverse();
  const ctx = context(events);
  for (const log of [events, events.filter((event) => event.client_seq !== 4)]) {
    const fold = foldEvents(log);
    // Materialize a chronological history from the original full-replay oracle.
    const equivalent = [0, 1, 2].map((day) => {
      const policy = policyAt(ctx.policy, fold, anchor + day);
      return change(day + 1, day, { new_amount: policy.new_amount, evidence_policy: policy.evidence_policy });
    });
    const expected = generate({ ...ctx, event_log: equivalent }, input.window);
    assertEquals(generate({ ...ctx, event_log: log }, input.window), expected);
  }
});

Deno.test("listening sees a future pace outside the window without changing today's policy", () => {
  const ctx = context([change(1, 1, { new_amount: { unit: "ayah", value: "1" } })]);
  ctx.curriculum = loadCurriculum({
    ...curriculum,
    rules: [...curriculum.rules, {
      id: "preview",
      when: { day_class: "study", session: "evening" },
      emit: { type: "listening", select: { tomorrow_new: {} }, listen_count: 1, ordering: 2 },
    }],
  });
  const { tasks } = generate(ctx, { from: date(0), to: date(0) });
  assertEquals(tasks.map((task) => [task.type, task.content]), [
    ["new_hifz", [{ surah: 1, ayah_start: 1, ayah_end: 2 }]],
    ["listening", [{ surah: 1, ayah_start: 3, ayah_end: 3 }]],
  ]);
});
