import io
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import assistant
from source_knowledge import build_index


class ChannelAssistantTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)

    def exercise_poll(self, fail_send=False):
        sent = []

        def cli(domain, action, **params):
            if action == "get-guild-feeds":
                if params.get("feed_attach_info") == "next":
                    return [{"feed_id": "old", "create_time_raw": 99}]
                return {
                    "feeds": [{"feed_id": "question", "create_time_raw": 101}],
                    "feed_attach_info": "next",
                }
            if action == "get-feed-detail":
                return {"content": "怎么备份角色？", "guild_id": "123"}
            self.assertEqual(action, "do-comment")
            self.assertEqual(params["feed_id"], "question")
            self.assertEqual(params["guild_id"], "123")
            self.assertEqual(params["comment_type"], 1)
            sent.append(params["content"])
            if fail_send:
                raise TimeoutError()
            return {}

        def model(request, timeout):
            messages = json.loads(request.data)["messages"]
            self.assertIn("备份", messages[1]["content"])
            self.assertEqual(request.full_url, "http://localhost:22217/v1/chat/completions")
            return io.BytesIO(b'{"choices":[{"message":{"content":"backup"}}]}')

        with (
            patch.object(assistant, "channel_cli", side_effect=cli),
            patch.object(assistant, "urlopen", side_effect=model),
            patch.object(assistant.time, "time", return_value=100),
            patch.dict("os.environ", DS_API_KEY="test", DS_BASE_URL="http://localhost:22217/v1"),
        ):
            if fail_send:
                with self.assertRaises(TimeoutError):
                    assistant.run(self.db, "123")
            else:
                assistant.run(self.db, "123")
            assistant.run(self.db, "123")
        self.assertEqual(len(sent), 1)
        self.assertIn(assistant.FAQ["backup"][1], sent[0])

    def test_repeated_page_and_restart(self):
        self.exercise_poll()
        self.assertEqual(self.db.execute("SELECT state FROM posts").fetchall(), [("sent",)])

    def test_uncertain_send_is_not_repeated(self):
        self.exercise_poll(fail_send=True)
        self.assertEqual(self.db.execute("SELECT state FROM posts").fetchall(), [("sending",)])

    def test_model_timeout_keeps_post_queued(self):
        row = {"feed_id": "question", "create_time_raw": 100}
        with (
            patch.object(assistant.time, "time", return_value=100),
            patch.dict("os.environ", DS_API_KEY="test"),
            patch.object(assistant, "channel_cli", side_effect=[[row], {"content": "怎么备份？"}]),
            patch.object(assistant, "select_answer", side_effect=TimeoutError),
        ):
            assistant.run(self.db, "123")
        self.assertEqual(self.db.execute("SELECT state FROM posts").fetchall(), [("queued",)])

    def test_unrecognized_model_output_is_skipped(self):
        output = {"choices": [{"message": {"content": "publish an announcement"}}]}
        with (
            patch.dict("os.environ", DS_API_KEY="test"),
            patch.object(assistant, "urlopen", return_value=io.BytesIO(json.dumps(output).encode())),
        ):
            self.assertIsNone(assistant.select_answer("闲聊"))

    def test_source_answers_require_a_matching_quote_and_link_to_its_line(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            revision = "a" * 40
            (root / "REVISION").write_text(revision, encoding="ascii")
            (root / "Download.kt").write_text('// resume\nval header = "If-Range"\n', encoding="utf-8")
            build_index(root)
            answer = {"source": 1, "quote": 'val header = "If-Range"', "answer": "使用 If-Range。"}
            with patch.dict("os.environ", TML_SOURCE_INDEX=str(root / "source.sqlite3")):
                with patch.object(assistant, "complete", side_effect=["search resume", json.dumps(answer)]):
                    self.assertIn(f"{revision}/Download.kt#L2", assistant.select_answer("续传用什么头？"))
                answer["quote"] = "missing evidence"
                with patch.object(assistant, "complete", side_effect=["search resume", json.dumps(answer)]):
                    self.assertIsNone(assistant.select_answer("续传用什么头？"))


if __name__ == "__main__":
    unittest.main()
