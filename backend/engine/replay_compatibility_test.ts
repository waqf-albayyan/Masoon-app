import { applyPolicyPatch, deriveTaskStatus, foldEvents, isPausedOn } from "./fold.ts";
import { assertEquals } from "./test_assertions.ts";
import { parseLocalDate, type PlanEvent, type PlanPolicy } from "./types.ts";

function event(seq: number, type: string, payload: Record<string, unknown>): PlanEvent {
  return {
    event_id: "e" + seq, type, payload, device_id: "device", client_seq: seq,
    occurred_at_local: "2026-07-12T23:30:00-07:00",
  };
}

const hearing = {
  kind: "named_listener_attestation", musammi_name: "Listener", time: "06:40",
  score: 0, mistake_count: 0, verified: true,
};
const day = parseLocalDate("2026-07-12");

Deno.test("a filled hearing advances without claiming a staff assessment", () => {
  const fold = foldEvents([event(1, "task.completed", { task_uid: "t", evidence: hearing })]);
  assertEquals(fold.completions.get("t")?.verified, true);
  assertEquals(fold.completions.get("t")?.verificationSource, "named_listener_attestation");
  assertEquals(deriveTaskStatus(fold, "t", day, day), "completed");
});

Deno.test("neither arbitrary nested flags nor malformed hearings qualify", () => {
  for (const change of [
    { kind: "self_check" }, { musammi_name: "  " }, { time: "24:00" }, { time: "01:60" },
    { score: "99" }, { score: 101 }, { mistake_count: -1 }, { verified: false }, { verified: "true" },
  ]) {
    const fold = foldEvents([event(1, "task.completed", { task_uid: "t", evidence: { ...hearing, ...change } })]);
    assertEquals(fold.completions.get("t")?.verified, false);
  }
});

Deno.test("last live completion replaces the pass in either direction and undo clears it", () => {
  const ordinary = event(2, "task.completed", { task_uid: "t" });
  for (const fields of [{ verified: true }, { evidence: { kind: "teacher_verification" } }, { evidence: hearing }]) {
    const pass = event(1, "task.completed", { task_uid: "t", ...fields });
    const undo = event(3, "task.uncompleted", { task_uid: "t" });
    const record = (events: PlanEvent[]) => foldEvents(events).completions.get("t");
    assertEquals(record([ordinary, pass, pass])?.verified, false);
    assertEquals(record([pass, { ...ordinary, superseded_by: "later" }])?.verified, true);
    assertEquals(record([ordinary, { ...pass, superseded_by: "later" }])?.verified, false);
    assertEquals(record([undo, pass])?.verified, false);
    assertEquals(record([undo, pass])?.verificationSource, undefined);
    assertEquals(record([ordinary, { ...pass, client_seq: 3 }])?.verified, true);
  }
});

Deno.test("unknown versions cannot complete, reverse, switch, override, pause or close a pause", () => {
  const future = [
    event(1, "task.completed", { task_uid: "future" }),
    event(2, "task.uncompleted", { task_uid: "live" }),
    event(3, "plan.curriculum_upgraded", { effective_from: "2026-07-12", slug: "next" }),
    event(4, "override.applied", { patch: { takrar_count: 2 } }),
    event(5, "plan.paused", { effective_from: "invalid" }),
    event(6, "plan.resumed", {}),
  ].map((e) => ({ ...e, schema_version: 2 }));
  const before = JSON.stringify(future);
  const fold = foldEvents([event(0, "task.completed", { task_uid: "live" }), ...future]);
  assertEquals([...fold.completions.keys()], ["live"]);
  assertEquals(fold.completions.get("live")?.completed, true);
  assertEquals([fold.policyTimeline, fold.curriculumTimeline, fold.pauses], [[], [], []]);
  assertEquals(fold.diagnostics.map((d) => d.code), future.map(() => "unsupported_version"));
  assertEquals(JSON.stringify(future), before);
});

Deno.test("malformed curriculum switches drop bundled patches atomically", () => {
  for (const change of [
    { effective_from: "2026-02-29" }, { slug: " " }, { slug: 1 }, { version: [] }, { policy_patch: [] },
  ]) {
    const fold = foldEvents([event(1, "plan.curriculum_upgraded", {
      slug: "next", effective_from: "2026-07-12", policy_patch: { takrar_count: 2 }, ...change,
    })]);
    assertEquals([fold.curriculumTimeline, fold.policyTimeline], [[], []]);
    assertEquals(fold.diagnostics, [{ eventId: "e1", code: "malformed_switch" }]);
  }
});

Deno.test("unknown patch names remain in history and supported siblings apply", () => {
  const patch = { future_setting: true, takrar_count: 2 };
  const fold = foldEvents([event(1, "plan.curriculum_upgraded", {
    slug: "next", effective_from: "2026-07-12", policy_patch: patch,
  })]);
  assertEquals(fold.diagnostics, [{ eventId: "e1", code: "unknown_patch_key" }]);
  assertEquals(fold.policyTimeline[0].patch, patch);
  const applied = applyPolicyPatch({} as PlanPolicy, fold.policyTimeline[0].patch);
  assertEquals(applied.takrar_count, 2);
  assertEquals("future_setting" in applied, false);
});

Deno.test("pause dates use civil days, reject conflicts and resume duplicate pauses once", () => {
  const tomorrow = "2026-07-13";
  for (const dates of [{ from: tomorrow }, { effective_from: tomorrow }, { from: tomorrow, effective_from: tomorrow }]) {
    const pause = event(1, "plan.paused", dates);
    const resume = event(3, "plan.resumed", { anchor: "2026-07-14" });
    const fold = foldEvents([pause, event(2, "plan.paused", dates), resume]);
    assertEquals([0, 1, 2].map((offset) => isPausedOn(fold, day + offset)), [false, true, false]);
  }
  assertEquals(foldEvents([event(1, "plan.paused", { effective_from: tomorrow, from: "2026-07-12" })]).pauses, []);
  assertEquals(foldEvents([event(1, "plan.paused", {})]).pauses, [{ from: day }]);
});

Deno.test("staff and legacy passes retain verified status, a listener cannot claim it with a flag", () => {
  for (const payload of [{ verified: true }, { evidence: { kind: "teacher_verification" } }]) {
    const fold = foldEvents([event(1, "task.completed", { task_uid: "t", ...payload })]);
    assertEquals(deriveTaskStatus(fold, "t", day, day), "verified");
  }
  const listener = event(1, "task.completed", { task_uid: "t", evidence: hearing, verified: true });
  assertEquals(deriveTaskStatus(foldEvents([listener]), "t", day, day), "completed");
});

Deno.test("invalid override dates never acquire plan-wide authority", () => {
  const patch = { takrar_count: 2 };
  const fold = foldEvents([
    event(1, "override.applied", { effective_from: "invalid", patch }),
    event(2, "override.applied", { patch }),
  ]);
  assertEquals(fold.diagnostics, [{ eventId: "e1", code: "malformed_policy" }]);
  assertEquals(fold.policyTimeline.length, 1);
  assertEquals(fold.policyTimeline[0].effectiveFrom === Number.NEGATIVE_INFINITY, true);
});

Deno.test("a submission remains open through its closing date", () => {
  const friday = parseLocalDate("2026-07-17");
  const saturday = parseLocalDate("2026-07-18");
  const sunday = parseLocalDate("2026-07-19");
  const empty = foldEvents([]);
  assertEquals(deriveTaskStatus(empty, "t", friday, saturday), "missed");
  assertEquals(deriveTaskStatus(empty, "t", friday, saturday, saturday), "pending");
  assertEquals(deriveTaskStatus(empty, "t", friday, sunday, saturday), "missed");
});
