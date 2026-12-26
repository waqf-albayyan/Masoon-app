"""Validate the public examples and exercise the current backup boundary."""

import json
from pathlib import Path
import unittest

from jsonschema import Draft202012Validator
from referencing import Registry, Resource

ROOT = Path(__file__).resolve().parents[2]
SCHEMAS = ROOT / "contracts/json-schema"
EXAMPLE = ROOT / "backend/examples/synthetic-plan"


def read(path):
    return json.loads(path.read_bytes())


class ContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        curriculum = read(SCHEMAS / "curriculum-v1.schema.json")
        record = read(SCHEMAS / "export-record-v1.schema.json")
        for schema in (curriculum, record):
            Draft202012Validator.check_schema(schema)
        registry = Registry().with_resource(curriculum["$id"], Resource.from_contents(curriculum))
        cls.curriculum = Draft202012Validator(curriculum)
        cls.record = Draft202012Validator(record, registry=registry)

    def test_curriculum_and_embedded_definition(self):
        original = read(EXAMPLE / "curriculum.json")
        self.curriculum.validate(original)
        for kinds in (None, ["quran"], ["poem"], ["quran", "poem"], ["other"], []):
            with self.subTest(kinds=kinds):
                meta = original["meta"].copy()
                meta.pop("corpora", None)
                if kinds is not None:
                    meta["corpora"] = kinds
                definition = {**original, "meta": meta}
                embedded = {"kind": "curriculum_definition", "definition": definition}
                expected = kinds in (None, ["quran"])
                self.assertEqual(self.curriculum.is_valid(definition), expected)
                self.assertEqual(self.record.is_valid(embedded), expected)

    def test_plan_and_legacy_records(self):
        plan = dict(kind="plan", id=read(EXAMPLE / "input.json")["plan_id"],
                    curriculum_slug="sample", curriculum_version="1.0.0",
                    created_at="2028-04-30T00:00:00Z", status="active")
        self.record.validate(plan)
        self.record.validate(dict(plan, corpus_id="quran"))
        self.assertFalse(self.record.is_valid(dict(plan, corpus_id="poem")))
        self.assertFalse(self.record.is_valid(dict(
            kind="corpus", plan_id=plan["id"], corpus_id="poem",
            content_ref_id="sample", content_ref_checksum="0" * 64,
        )))

    def test_reference_only_examples(self):
        for directory in (EXAMPLE, ROOT / "apps/android/fixtures/synthetic-plan",
                          ROOT / "apps/ios/Packages/Tests/MasoonCurriculumTests/Fixtures/synthetic-plan"):
            with self.subTest(directory=directory.relative_to(ROOT)):
                plan = read(directory / "input.json")
                self.assertEqual(plan["corpus_ref"]["kind"], "quran")
                curriculum = read(directory / plan["curriculum_definition"])
                self.curriculum.validate(curriculum)
                self.assertEqual(curriculum["meta"]["corpora"], ["quran"])
                index = read(directory / plan["corpus_ref"]["path"])
                self.assertEqual(index, read(EXAMPLE / "quran-ref.json"))
                self.assertEqual(set(index), {"surah_ayah_counts", "page_starts", "juz_starts",
                                              "rub_starts", "source"})


if __name__ == "__main__":
    unittest.main()
