import unittest
from unittest.mock import patch

import assistant
from mod_report import report


class ModReportTests(unittest.TestCase):
    def test_workshop_id_overrides_guessed_mod_name(self):
        job = report("Mod Demo crash 工坊 ID 12345678 模组版本 1.2.3 tML 2026.09.3.1 at Demo.UI.Draw(x)")
        self.assertEqual(job, dict(item="12345678", frames=["Demo.UI.Draw"], version="1.2.3", loader="2026.09.3.1"))

    def test_normal_installation_question(self):
        self.assertIsNone(report("怎么安装模组？"))

    def test_evidence_survives_model_outage(self):
        item = dict(status="found", name="Demo", version="1.2", loader="2026.9.3.1", cached=True,
                    id="12345678", frame="Demo.UI.Draw", code="public void Draw() {}")
        with patch.object(assistant, "request_inspection", return_value=item), patch.object(assistant, "complete", side_effect=TimeoutError):
            result = assistant.select_answer("Demo 报错 at Demo.UI.Draw(x)")
        self.assertIn("Demo.UI.Draw", result)
        self.assertIn("工坊缓存", result)
