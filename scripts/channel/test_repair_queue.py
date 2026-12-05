import sqlite3
import unittest
from contextlib import closing
from unittest.mock import patch

from repair_queue import connect, enqueue, rpc


class QueueTests(unittest.TestCase):
    def test_leases_recover_and_stale_workers_cannot_finish(self):
        db = connect(":memory:")
        db.execute("INSERT INTO reports(id,report,created) VALUES('test','crash',1)")
        db.commit()
        with patch("repair_queue.time.time", return_value=10):
            first = rpc(db, {"op": "claim"})
            self.assertIsNone(rpc(db, {"op": "claim"}))
        with patch("repair_queue.time.time", return_value=4000):
            second = rpc(db, {"op": "claim"})
            with self.assertRaises(ValueError):
                rpc(db, dict(op="finish", id="test", lease=first["lease"], state="pr", result="old"))
            rpc(db, dict(op="finish", id="test", lease=second["lease"], state="pr", result="verified"))
            self.assertIsNone(rpc(db, {"op": "claim"}))
        db.close()

    def test_report_is_deduplicated_and_redacted(self):
        import tempfile
        from pathlib import Path
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)/"reports.db"
            with patch("repair_queue.connect", side_effect=lambda: connect(path)):
                for _ in range(2):
                    enqueue("feed", "error with password: sensitive_value")
                enqueue("normal", "hello")
            with closing(sqlite3.connect(path)) as db:
                self.assertEqual(db.execute("SELECT report FROM reports").fetchall(), [("error with [redacted]",)])
