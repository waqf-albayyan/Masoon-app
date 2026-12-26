# Testing a contribution

The [planner example](../backend/README.md) prints one row per task and a final state. Start with its focused test to check expected ranges, dates and deterministic task IDs. Change one fixture input at a time and explain any expected output changes in your PR.

- For Swift and Kotlin planning changes, run the focused unit check and fixture runner in the [Swift guide](../apps/ios/README.md) and [Kotlin guide](../apps/android/README.md). Compare task order, identifiers, ranges and final state across affected implementations.
- For changes to event validation, ordering and pagination, run the [sync tests](../backend/sync/README.md).
- For interface changes, exercise the [SwiftUI](../mobile-ui/ios/README.md) or [Compose](../mobile-ui/android/README.md) example in both languages. Check right-to-left layout, large text, and accessibility labels. Record the OS version and which interactions you personally verified.
- For changes to serialized fields, check the expected shape and compatibility with the [schemas](../contracts/README.md).

Use synthetic fixtures and include the commands and outcomes in the PR. Record compiler or device checks separately from a read of the source.


## Compare the same plan across languages

The TypeScript, Swift and Kotlin runners can all read `backend/examples/synthetic-plan`. With Deno 2, the Swift package toolchain and Gradle 9.5.1 available, run these commands from the repository root. Each comparison exits successfully when the five task rows and final state match byte-for-byte.

```sh
output_dir=$(mktemp -d)
deno run --no-config --no-remote --allow-read=backend/examples/synthetic-plan backend/engine/fixture_runner.ts backend/examples/synthetic-plan > "$output_dir/ts.stream"
swift run --package-path apps/ios/Packages FixtureRunner backend/examples/synthetic-plan > "$output_dir/swift.stream"
gradle -p apps/android --quiet :core:curriculum:fixtureRun --args=../../backend/examples/synthetic-plan > "$output_dir/kotlin.stream"
cmp "$output_dir/ts.stream" "$output_dir/swift.stream"
cmp "$output_dir/ts.stream" "$output_dir/kotlin.stream"
```

## Check the example and backup schemas

Run the following from the repository root with Python 3.9+ and uv. The first run resolves the MIT-licensed test dependency from PyPI. The test checks accepted and rejected records, embedded curricula and all three example inputs.

```sh
uv run --no-project --with jsonschema==4.25.1 python -B tests/planner_parity/test_contracts.py
```

## Check replay behavior

Run the [parity gate](../tests/planner_parity/check.py) from the repository root on macOS with Python 3.9+, Deno 2, Swift 5.10+, JDK 21 and Gradle 9.5.1. The replay scripts use only the standard library. The separate contract check uses `jsonschema` for Draft 2020-12 validation, including embedded curriculum references. The first Gradle run needs access to its dependency repositories.

```sh
python3 -B tests/planner_parity/test_check.py
python3 -B tests/planner_parity/check.py
```

The first command tests the gate itself, including a deliberately wrong range shared by all three runners. The second runs each planner on the unchanged example and seven synthetic histories. It checks every byte against a [fixed expected stream](../tests/planner_parity/expected), then checks all three pairs of runners. A successful run reports 24 expected and 24 pairwise comparisons. A failed runner, missing history, missing expected output or disagreement fails the gate. The [workflow](../.github/workflows/parity.yml) runs on every pull request and push to main, including changes confined to schemas or the workflow itself.

The [event histories](../tests/planner_parity/events.json) refer to the first task of the published sample. Each replay sets the local date to May 1, 2028, and leaves May 2–3 projected. Only the two verification cases require verified advancement. Each history runs in its own temporary directory.

| Case | Expected behavior | Tasks | Final cursor and status |
| --- | --- | ---: | --- |
| original | All three days are projected from April 30. | 5 | exhausted, completed |
| baseline | May 1 is still open. May 2 repeats positions 1–2. | 4 | 1:5 active |
| upgrade | Ignore a curriculum upgrade with an invalid effective date. | 4 | 1:5 active |
| patch | Ignore an unknown policy setting. | 4 | 1:5 active |
| opaque | A version 2 event with a familiar type earns no credit. | 4 | 1:5 active |
| attested | A valid named listener attestation advances the personal plan. | 5 | exhausted, completed |
| replaced | The last live completion is a self-check. Earlier verification no longer counts. | 4 | 1:5 active |
| paused | The pause takes effect on May 3. Keep the first two evenings. | 2 | 1:3 paused |

Review expected rows independently using the [stream and task ID rules](architecture/ENGINE_PARITY.md). Two of the ten synthetic positions on the first page weigh 0.2 pages, so the sample rates give five minutes for new work and two for review. Review covers the previous day's completed portion. May 1 incurs no debt while open. The completed checkpoint includes projected work and does not certify actual completion. Never regenerate expectations from a planner's output.
