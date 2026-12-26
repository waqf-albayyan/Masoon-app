# TypeScript planning engine

Run the planner from the repository root with [Deno 2](https://deno.com/).

```sh
deno run --no-config --no-remote --no-prompt --allow-read=backend/examples/synthetic-plan backend/engine/fixture_runner.ts backend/examples/synthetic-plan
```

The example projects three evenings of study from six synthetic coordinates.
It prints three new memorization tasks, two reviews, and a `#STATE` line with
`status=completed`. The example's `today` precedes the plan start.

```text
2028-05-01|study|evening|1|new_hifz|learn_ayahs|1:1-2|||||5|self|first_active_day|8c5f4a8d-6a6f-501a-af5e-0576aed77ef9
```

This row assigns the first two positions, estimates five minutes, and uses
a self-check for completion. The last field is a deterministic task ID.

## Change the example

- [input.json](examples/synthetic-plan/input.json) selects the content, starting
  position, date window, pace, and event log.
- [curriculum.json](examples/synthetic-plan/curriculum.json) defines study days,
  the new-material and review rules, and when the plan completes.
- [quran-ref.json](examples/synthetic-plan/quran-ref.json) supplies synthetic
  coordinates in the Quran index format. Its 114 rows each contain six slots.
  The first artificial page contains ten slots, so each is worth 100,000
  micropages. All counts and boundaries are for testing only. No Quran
  text, edition, or real page or juzʾ data is included.

## Use the engine from TypeScript

Load the curriculum with `loadCurriculum` from [dsl.ts](engine/dsl.ts) and
the reference with `loadQuranIndex` from [quran_index.ts](engine/quran_index.ts).
Pass them to
`generate(context, window)` in [generator.ts](engine/generator.ts). The context
supplies a policy, calendar, starting position, event log, and explicit `today`
date. The generator returns tasks and a state snapshot. Its inputs and results
require no network, credentials, or database. Use validated curriculum and index
documents you have permission to use. The Qur’an adapter takes supplied
reference data.

Howard Hinnant documented the civil-date formulas used by
[types.ts](engine/types.ts) and dedicated those formulas to the public domain.
[Chrono-compatible date algorithms](https://howardhinnant.github.io/date_algorithms.html#Summary)

## Run the focused tests

```sh
deno test --no-config --no-remote --no-prompt --allow-read=backend/examples/synthetic-plan backend/engine/types_test.ts backend/engine/uuid5_test.ts backend/examples/synthetic-plan/fixture_test.ts
```
