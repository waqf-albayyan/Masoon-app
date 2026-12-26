"""Replay the public synthetic plan with each engine. Run from the repository root."""

import argparse
import difflib
import itertools
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
EXAMPLE = HERE.parents[1] / "backend/examples/synthetic-plan"
# Maps a required history to its checkpoint and event schema versions, in order.
HISTORIES = {
    "baseline": ("active", []),
    "upgrade": ("active", [1]),
    "patch": ("active", [1]),
    "opaque": ("active", [2]),
    "attested": ("completed", [1]),
    "replaced": ("active", [1, 1]),
    "paused": ("paused", [1]),
}
ENGINES = ("typescript", "swift", "kotlin")


def fixtures(root, example=EXAMPLE, vectors=HERE):
    logs = json.loads((vectors / "events.json").read_bytes())
    if logs.keys() != HISTORIES.keys():
        raise ValueError(f"Missing or unexpected histories: {logs.keys() ^ HISTORIES.keys()}")
    expected = {}
    for status, count in (("active", 4), ("completed", 5), ("paused", 2)):
        stream = (vectors / "expected" / f"{status}.stream").read_bytes()
        rows = stream.split(b"\n")
        if (
            len(rows) != count + 2
            or rows[-1]
            or not rows[-2].startswith(b"#STATE|")
            or not rows[-2].endswith(b"|status=" + status.encode())
            or any(len(row.split(b"|")) != 15 for row in rows[:-2])
        ):
            raise ValueError(f"Invalid expected stream: {status}")
        expected[status] = stream

    # Keep the published projection unchanged. Replay May 1 as an open day.
    cases = {"original": (example.resolve(), expected["completed"])}
    for name, (status, versions) in HISTORIES.items():
        events = logs[name]
        if [event["schema_version"] for event in events] != versions:
            raise ValueError(f"{name}: expected event versions {versions}")
        folder = root / name
        folder.mkdir()
        plan = json.loads((example / "input.json").read_bytes())
        plan.update(today="2028-05-01", event_log=events)
        curriculum = json.loads((example / "curriculum.json").read_bytes())
        if name in ("attested", "replaced"):
            curriculum["advancement"] = {"require_verified": True}
        (folder / "input.json").write_text(json.dumps(plan))
        (folder / "curriculum.json").write_text(json.dumps(curriculum))
        shutil.copyfile(example / "quran-ref.json", folder / "quran-ref.json")
        cases[name] = (folder, expected[status])
    return cases


def compare(name, expected, outputs):
    if outputs.keys() != set(ENGINES):
        raise ValueError(f"{name}: expected streams from {ENGINES}, got {list(outputs)}")
    failures = []
    streams = {"expected": expected, **outputs}
    for a, b in itertools.combinations(streams, 2):
        if streams[a] != streams[b]:
            diff = difflib.unified_diff(
                streams[a].decode().splitlines(keepends=True),
                streams[b].decode().splitlines(keepends=True),
                fromfile=a, tofile=b, n=0,
            )
            failures.append(f"{name}: {a} != {b}\n" + "".join(diff))
    return failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--example", type=Path, default=EXAMPLE, help="Synthetic plan directory")
    parser.add_argument("--typescript", default="backend/engine/fixture_runner.ts",
                        help="Path to the Deno fixture runner")
    parser.add_argument("--gradle", default="gradle", help="Gradle executable or wrapper path")
    args = parser.parse_args()
    failures = []
    with tempfile.TemporaryDirectory() as tmp:
        cases = fixtures(Path(tmp).resolve(), args.example)
        for name, (folder, expected) in cases.items():
            commands = {
                "typescript": ["deno", "run", "--no-config", "--no-remote", "--no-prompt",
                               f"--allow-read={folder}", args.typescript, folder],
                "swift": ["swift", "run", "--package-path", "apps/ios/Packages", "FixtureRunner", folder],
                "kotlin": [args.gradle, "-p", "apps/android", "--quiet",
                           ":core:curriculum:fixtureRun", f'--args="{folder}"'],
            }
            outputs = {}
            for engine, command in commands.items():
                print(f"{name}: {engine}", flush=True)
                result = subprocess.run(command, stdout=subprocess.PIPE)
                if result.returncode:
                    failures.append(f"{name}: {engine} exited {result.returncode}")
                outputs[engine] = result.stdout
            failures.extend(compare(name, expected, outputs))
    if failures:
        sys.exit("\n".join(failures))
    print(f"Passed {len(cases)} cases, {len(cases) * 3} expected and {len(cases) * 3} pairwise comparisons.")


if __name__ == "__main__":
    main()
