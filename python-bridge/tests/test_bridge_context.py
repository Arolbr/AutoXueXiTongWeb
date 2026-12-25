"""Bridge 隔离与资源回收回归测试（不联网、不登录真实学习通）。"""
from __future__ import annotations

import os
import io
import json
import subprocess
import sys
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "python-core"))
os.environ.setdefault("SUPERSTAR_HOME", str(ROOT / "python-core"))
sys.path.insert(0, str(ROOT / "python-bridge"))
import bridge  # noqa: E402


class TaskContextTest(unittest.TestCase):
    def test_ack_requires_both_task_and_execution_id(self):
        ctx = bridge.TaskExecutionContext("task-7", "exec-a")
        tmp = ctx.tmp_path
        self.assertTrue(tmp.exists())
        # taskId 错 / executionId 错 / 两者都错 都不能确认
        self.assertFalse(ctx.acknowledge("task-8", "exec-a", True))
        self.assertFalse(ctx.acknowledge("task-7", "exec-b", True))
        self.assertFalse(ctx.acknowledge("task-8", "exec-b", True))
        self.assertFalse(ctx.ack_event.is_set())
        self.assertTrue(ctx.acknowledge("task-7", "exec-a", True))
        self.assertIs(ctx.wait_ack(0.2), True)
        ctx.cleanup()
        self.assertFalse(tmp.exists())

    def test_denied_ack_and_timeout(self):
        ctx = bridge.TaskExecutionContext("t", "e")
        self.assertTrue(ctx.acknowledge("t", "e", False))
        self.assertIs(ctx.wait_ack(0.2), False)
        ctx.cleanup()
        ctx2 = bridge.TaskExecutionContext("t2", "e2")
        start = time.time()
        self.assertIsNone(ctx2.wait_ack(0.15))
        self.assertLess(time.time() - start, 1.5)
        ctx2.cleanup()


class LoginSessionTest(unittest.TestCase):
    def test_captcha_queues_are_isolated_per_session(self):
        a = bridge.LoginSession("password", "login-a")
        b = bridge.LoginSession("password", "login-b")
        try:
            self.assertNotEqual(a.id, b.id)
            self.assertNotEqual(a.temp_dir.name, b.temp_dir.name)
            self.assertTrue(a.temp_dir.name in str(a.cookie_file))
            bridge._register_login_session(a)
            bridge._register_login_session(b)
            self.assertIs(bridge._resolve_login_session("login-a"), a)
            self.assertIs(bridge._resolve_login_session("login-b"), b)
            self.assertIs(bridge._resolve_login_session("", "password"), b)  # 无 id 时取最近的默认会话
            a.captcha_q.put("1111")
            import queue
            self.assertEqual(a.captcha_q.get_nowait(), "1111")
            with self.assertRaises(queue.Empty):
                b.captcha_q.get_nowait()   # 不会串线
        finally:
            da, db = a.temp_dir.name, b.temp_dir.name
            bridge._unregister_login_session(a)
            bridge._unregister_login_session(b)
            self.assertFalse(Path(da).exists())
            self.assertFalse(Path(db).exists())
            self.assertIsNone(bridge._resolve_login_session("login-a"))
            self.assertIsNone(bridge._resolve_login_session("login-b"))

    def test_cancel_wakes_captcha_wait_and_marks_event(self):
        s = bridge.LoginSession("password")
        try:
            s.cancel()
            self.assertTrue(s.cancel_event.is_set())
            self.assertIn(s.captcha_q.get_nowait(), ("",))
        finally:
            bridge._unregister_login_session(s)


class ProcessKillTest(unittest.TestCase):
    def test_kill_process_tree_really_stops_child(self):
        p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            start = time.time()
            bridge._kill_process_tree(p)
            self.assertIsNotNone(p.poll())
            self.assertLess(time.time() - start, 10)
        finally:
            if p.poll() is None:
                p.kill()

    def test_password_login_timeout_kills_child_and_releases_resources(self):
        old_out, old_timeout = bridge._OUT, bridge.LOGIN_TIMEOUT
        buf = io.StringIO()
        bridge._OUT = buf
        bridge.LOGIN_TIMEOUT = 0.6
        try:
            bridge.do_login("timeout-demo-user", "timeout-demo-pass", "timeout-login-test")
        finally:
            bridge._OUT = old_out
            bridge.LOGIN_TIMEOUT = old_timeout
        events = [json.loads(l) for l in buf.getvalue().splitlines() if l.strip()]
        self.assertTrue(any(e.get("type") == "login" and e.get("ok") is False for e in events), events)
        self.assertFalse(any(e.get("type") == "login" and e.get("ok") is True for e in events))
        self.assertEqual(len(bridge._LOGIN_CHILD_PROCS), 0)
        self.assertIsNone(bridge._resolve_login_session("timeout-login-test"))
        self.assertEqual(len(bridge._TEMP_DIRS), 0)


if __name__ == "__main__":
    unittest.main()
