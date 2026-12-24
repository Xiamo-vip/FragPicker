import contextlib
import copy
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import progress_audit as audit


class ProgressAuditTest(unittest.TestCase):
    def setUp(self):
        self.data = audit.load(audit.ROOT / "docs/competition-progress.json")

    def test_complete_inventory_has_all_stages_without_claiming_goal_complete(self):
        audit.validate(self.data)
        s = audit.summary(self.data)
        self.assertEqual(117, s["bundles"])
        self.assertEqual(609, s["subchecks"])
        self.assertEqual({"V": 10, "C": 43, "P": 36, "M": 14, "E": 14}, s["states"])
        self.assertFalse(s["fullGoalComplete"])

    def test_render_is_deterministic_and_checked_in_report_is_current(self):
        rendered = audit.render(self.data)
        self.assertEqual(rendered, audit.render(copy.deepcopy(self.data)))
        self.assertEqual(rendered, (audit.ROOT / "docs/COMPETITION_PROGRESS.md").read_text(encoding="utf-8"))
        self.assertIn("不按文件数、代码行数或测试数量算完成率", rendered)
        self.assertIn("不是功能判定", rendered)

    def test_rejects_omitted_stage_and_duplicate_id(self):
        for mutate in (lambda d: d["stages"].pop("12"),
                       lambda d: d["requirements"].append(copy.deepcopy(d["requirements"][0]))):
            d = copy.deepcopy(self.data); mutate(d)
            with self.assertRaises(audit.InvalidAudit):
                audit.validate(d)

    def test_rejects_completion_status_shortcut_or_verified_without_proof(self):
        for mutate in (lambda d: d.update(fullGoalComplete=True),
                       lambda d: d["requirements"][0].update(state="DONE"),
                       lambda d: d["requirements"][0].update(state="V", proofRefs=[])):
            d = copy.deepcopy(self.data); mutate(d)
            with self.assertRaises(audit.InvalidAudit):
                audit.validate(d)

    def test_rejects_missing_or_duplicate_explicit_subchecks(self):
        for checks in ([], ["a", "a"], [None]):
            d = copy.deepcopy(self.data); d["requirements"][0]["checks"] = checks
            with self.assertRaises(audit.InvalidAudit):
                audit.validate(d)

    def test_rejects_private_or_escaping_paths_and_raw_trace_proofs(self):
        for path in ("Server/.env", "../outside", "/absolute", "C:/secret", "Server/run.env",
                     "docs/account-private.json", "Server\\file", "./README.md"):
            with self.assertRaises(audit.InvalidAudit):
                audit.relative(path)
        with self.assertRaises(audit.InvalidAudit):
            audit.relative(".fragpicker-runtime/run/private.log", proof=True)
        audit.relative(".fragpicker-runtime/run/VERIFICATION.txt", proof=True)
        audit.relative("Server/.env.example")

    def test_duplicate_fields_nonfinite_and_malformed_json_are_not_silently_accepted(self):
        with tempfile.TemporaryDirectory() as directory:
            p = Path(directory) / "input.json"
            for content in ('{"state":1,"state":2}', '{"value":NaN}', '{'):
                p.write_text(content, encoding="utf-8")
                with self.assertRaises((audit.InvalidAudit, ValueError)):
                    audit.load(p)

    def fixture(self, root):
        p = root / "source.txt"; p.write_text("source", encoding="utf-8")
        return {"evidence": {"source.txt": {"kind": "file", "sha256": hashlib.sha256(p.read_bytes()).hexdigest()}},
                "proofs": {"sample": {"path": ".fragpicker-runtime/sample/VERIFICATION.txt",
                                      "sha256": hashlib.sha256(b"fixture report").hexdigest()}}}

    def test_missing_optional_local_reports_remain_missing_not_passed(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); data = self.fixture(root)
            result = audit.inspect(data, root)
            self.assertEqual(["sample"], result["localReportsMissing"])
            self.assertEqual(0, result["localReportsPresent"])
            self.assertFalse(result["fullGoalComplete"])
            with self.assertRaises(audit.InvalidAudit):
                audit.inspect(data, root, strict_local=True)

    def test_changed_source_or_report_requires_manual_review(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); data = self.fixture(root)
            p = root / "source.txt"; p.write_text("changed", encoding="utf-8")
            with self.assertRaises(audit.InvalidAudit):
                audit.inspect(data, root)
            p.write_text("source", encoding="utf-8")
            report = root / data["proofs"]["sample"]["path"]; report.parent.mkdir(parents=True)
            report.write_text("not the archived report", encoding="utf-8")
            with self.assertRaises(audit.InvalidAudit):
                audit.inspect(data, root)

    def test_snapshot_check_does_not_modify_states_or_catalog(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); data = self.fixture(root); before = copy.deepcopy(data)
            audit.inspect(data, root)
            self.assertEqual(before, data)
        before = copy.deepcopy(self.data)
        audit.render(self.data); audit.summary(self.data)
        self.assertEqual(before, self.data)

    def test_table_partition_must_account_for_every_named_domain(self):
        d = copy.deepcopy(self.data); d["tableNameAudit"]["notFound"] = []
        with self.assertRaises(audit.InvalidAudit):
            audit.validate(d)

    def test_containment_is_checked_even_for_existing_external_evidence(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(audit.InvalidAudit):
                audit.contained(Path(directory), "../outside")

    def test_default_cli_is_offline_and_does_not_certify_runtime(self):
        with patch("socket.socket", side_effect=AssertionError("network forbidden")), contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(0, audit.main([]))
        result = json.loads(out.getvalue())
        self.assertFalse(result["fullGoalComplete"])
        self.assertNotIn("inspection", result)

    def test_invalid_cli_returns_nonzero_without_echoing_catalog_payload(self):
        with tempfile.TemporaryDirectory() as directory:
            p = Path(directory) / "bad.json"; p.write_text('{"schema":"private-value"}', encoding="utf-8")
            with contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(2, audit.main(["--catalog", str(p)]))
            self.assertNotIn("private-value", err.getvalue())

    def test_wrong_object_types_are_rejected_before_using_mapping_methods(self):
        for field, value in (("stages", list(self.data["stages"])), ("stateLabels", "VCPME"),
                             ("tableNameAudit", True), ("proofs", []), ("evidence", [])):
            data = copy.deepcopy(self.data); data[field] = value
            with self.assertRaises(audit.InvalidAudit):
                audit.validate(data)

    def test_cli_wrong_mapping_type_is_a_controlled_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            p = Path(directory) / "wrong.json"
            data = copy.deepcopy(self.data); data["stages"] = list(data["stages"])
            p.write_text(json.dumps(data), encoding="utf-8")
            with contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(2, audit.main(["--catalog", str(p)]))
            self.assertIn("AUDIT_INVALID", err.getvalue())
            self.assertNotIn("Traceback", err.getvalue())


if __name__ == "__main__":
    unittest.main()
