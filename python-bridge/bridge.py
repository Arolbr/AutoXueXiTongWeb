"""superstar ↔ Java 的 JSONL 桥。

控制台交互（验证码、人脸/扫码）全部搬到这里，转成事件推给前端：

命令（Java → Python，stdin，一行一条）
    {"cmd":"start","config":"<config.ini 文本>"}
    {"cmd":"login","username":"...","password":"..."}
    {"cmd":"captcha","value":"ab3d"}        ← 前端弹窗提交的验证码
    {"cmd":"stop"}

事件（Python → Java，stdout，一行一条）
    {"type":"hello","version":"Kanade-1.34 version"}
    {"type":"lane","lane":"video","title":"...","ratio":0.42,"done":3,"fail":0,"pending":2,"detail":""}
    {"type":"log","level":"INFO","code":"","msg":"..."}
    {"type":"captcha","image":"<base64 png>","attempt":1,"timeout":120}
    {"type":"scan","reason":"face","image":"<base64 png>","tip":"请用学习通 App 扫码/完成人脸"}
    {"type":"login","ok":true,"name":"谭建宇","uid":"..."}
    {"type":"task","status":"finished","report":{...}}
"""
from __future__ import annotations

import base64
import atexit
import contextlib
import json
import pathlib
import os
import queue
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from pathlib import Path

SUPERSTAR_DIR = os.environ.get("SUPERSTAR_HOME", r"R:\SuperStar")
if SUPERSTAR_DIR not in sys.path:
    sys.path.insert(0, SUPERSTAR_DIR)

from superstar import version_label                     # noqa: E402
from superstar import ui as ui_state                    # noqa: E402
from superstar.captcha import set_prompt_hook           # noqa: E402
from superstar.config import load                       # noqa: E402
from superstar.logger import current_channel, get, setup  # noqa: E402
from superstar.runner import Runner                     # noqa: E402

_OUT = sys.stdout
_LOCK = threading.Lock()
_WORKER: threading.Thread | None = None

# ---------------------------------------------------------------- 资源与上下文隔离 ----
# 所有 bridge 自己创建的临时目录统一注册，退出/任务/登录结束时清理；绝不触碰 Java 传来的持久 cookie 文件。
_TEMP_LOCK = threading.Lock()
_TEMP_DIRS: set = set()


def _make_temp_dir(prefix: str):
    td = tempfile.TemporaryDirectory(prefix=prefix)
    with _TEMP_LOCK:
        _TEMP_DIRS.add(td)
    return td


def _cleanup_temp_dir(td) -> None:
    if td is None:
        return
    with _TEMP_LOCK:
        _TEMP_DIRS.discard(td)
    try:
        td.cleanup()
    except Exception:  # noqa: BLE001
        pass


def _cleanup_all_temp_dirs() -> None:
    with _TEMP_LOCK:
        dirs = list(_TEMP_DIRS)
        _TEMP_DIRS.clear()
    for td in dirs:
        try:
            td.cleanup()
        except Exception:  # noqa: BLE001
            pass


atexit.register(_cleanup_all_temp_dirs)


class TaskExecutionContext:
    """一次任务执行的独立上下文：临时目录 + 严格绑定 taskId/executionId 的启动 ACK。"""

    def __init__(self, task_id: str = "", execution_id: str = ""):
        self.task_id = str(task_id or "")
        self.execution_id = str(execution_id or "")
        self.temp_dir = _make_temp_dir("superstar-")
        self.tmp_path = Path(self.temp_dir.name)
        self.ack_event = threading.Event()
        self._lock = threading.Lock()
        self._ack_ok = False
        self.closed = False

    def acknowledge(self, task_id: str, execution_id: str, ok: bool) -> bool:
        with self._lock:
            if self.closed:
                return False
            # taskId 与 executionId 必须同时匹配，错配的 ACK 绝不唤醒任务
            if str(task_id or "") != self.task_id or str(execution_id or "") != self.execution_id:
                return False
            self._ack_ok = bool(ok)
            self.ack_event.set()
            return True

    def wait_ack(self, timeout: float) -> bool | None:
        if not self.ack_event.wait(timeout=max(0.1, float(timeout))):
            return None
        with self._lock:
            return self._ack_ok

    def cleanup(self) -> None:
        with self._lock:
            self.closed = True
        _cleanup_temp_dir(self.temp_dir)
        self.temp_dir = None


_SESSION_LOCK = threading.RLock()
_LOGIN_SESSIONS: dict[str, "LoginSession"] = {}
_DEFAULT_LOGIN_SESSION: "LoginSession | None" = None
_LOGIN_TLS = threading.local()
_LOGIN_CHILD_PROCS: set[subprocess.Popen] = set()
LOGIN_TIMEOUT = float(os.environ.get("SUPERSTAR_LOGIN_TIMEOUT", "110") or 110)
LOGIN_SESSION_TTL = float(os.environ.get("SUPERSTAR_LOGIN_SESSION_TTL", "900") or 900)


class LoginSession:
    """一次登录的独立上下文：独立临时目录、独立验证码队列、取消事件与资源清理。"""

    def __init__(self, kind: str = "password", login_id: str = ""):
        self.kind = kind
        self.id = login_id or uuid.uuid4().hex[:12]
        self.temp_dir = _make_temp_dir("ss-login-")
        self.cookie_file = Path(self.temp_dir.name) / "cookies.json"
        self.captcha_q: "queue.Queue[str]" = queue.Queue()
        self.cancel_event = threading.Event()
        self.ready = threading.Event()
        self.created_at = time.time()
        self.ex = None
        self.closed = False
        self.finished = threading.Event()
        self._lock = threading.Lock()

    def cancel(self) -> None:
        self.cancel_event.set()
        try:
            self.captcha_q.put_nowait("")
        except Exception:  # noqa: BLE001
            pass
        try:
            sess = getattr(self.ex, "s", None)
            if sess is not None and hasattr(sess, "close"):
                sess.close()
        except Exception:  # noqa: BLE001
            pass

    def cleanup(self) -> None:
        with self._lock:
            if self.closed:
                return
            self.closed = True
        self.cancel()
        _cleanup_temp_dir(self.temp_dir)


def _register_login_session(session: LoginSession) -> None:
    global _DEFAULT_LOGIN_SESSION
    with _SESSION_LOCK:
        _LOGIN_SESSIONS[session.id] = session
        _DEFAULT_LOGIN_SESSION = session


def _unregister_login_session(session: LoginSession) -> None:
    global _DEFAULT_LOGIN_SESSION
    with _SESSION_LOCK:
        _LOGIN_SESSIONS.pop(session.id, None)
        if _DEFAULT_LOGIN_SESSION is session:
            _DEFAULT_LOGIN_SESSION = None
    session.finished.set()
    session.cleanup()


def _resolve_login_session(session_id: str = "", kind: str = "") -> "LoginSession | None":
    with _SESSION_LOCK:
        if session_id:
            s = _LOGIN_SESSIONS.get(str(session_id))
            if s is not None and (not kind or s.kind == kind):
                return s
            return None
        s = _DEFAULT_LOGIN_SESSION
        if s is not None and (not kind or s.kind == kind):
            return s
        return None


def _reap_login_sessions() -> None:
    """回收超时/已取消且线程已结束或超过 TTL 的登录会话，避免临时目录与对象永久占用。"""
    now = time.time()
    with _SESSION_LOCK:
        sessions = list(_LOGIN_SESSIONS.values())
    for s in sessions:
        age = now - s.created_at
        if age > LOGIN_SESSION_TTL or (s.cancel_event.is_set() and s.finished.is_set()):
            s.cancel()
            if s.finished.is_set() or age > LOGIN_SESSION_TTL + 30:
                _unregister_login_session(s)


def _kill_process_tree(proc: subprocess.Popen) -> None:
    try:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
        else:
            proc.kill()
    except Exception:  # noqa: BLE001
        try:
            proc.kill()
        except Exception:  # noqa: BLE001
            pass
    try:
        proc.wait(timeout=3)
    except Exception:  # noqa: BLE001
        pass


_CURRENT_TASK_LOCK = threading.Lock()
_CURRENT_TASK: TaskExecutionContext | None = None


def emit(**event) -> None:
    with _LOCK:
        _OUT.write(json.dumps(event, ensure_ascii=False) + "\n")
        _OUT.flush()


# ---------------------------------------------------------------- 日志桥 ----
def _attach_log_bridge() -> None:
    import logging

    handler = logging.Handler()
    handler.setLevel(logging.DEBUG)

    def _emit(record: logging.LogRecord) -> None:
        try:
            msg = record.getMessage()
            lvl = str(record.levelname or "INFO").upper()
            if lvl == "WARNING":
                lvl = "WARN"
            elif lvl == "CRITICAL":
                lvl = "FATAL"
            emit(type="log", level=lvl,
                 channel=getattr(record, "channel", "") or current_channel(),
                 ts=int(getattr(record, "created", time.time()) * 1000),
                 code=getattr(record, "code", "") or "", msg=msg[:2000])
            # 人脸/扫码：学习通要求手机 App 完成，网页端改为弹二维码
            if ("扫码" in msg) or ("核验" in msg and "手机" in msg) or ("人脸" in msg and "手机" in msg):
                # 人脸/二维码页常常是异步渲染的：第一张截图可能还是空白。
                # 这里等一下再截，最多试 3 次，取第一张非空的。
                shot = ""
                try:
                    import time as _t

                    from superstar.browser import FACE_PLAYER, LAST_ACTIVE

                    player = FACE_PLAYER or LAST_ACTIVE
                    for _ in range(6):
                        _t.sleep(1.5)
                        player = FACE_PLAYER or LAST_ACTIVE or player
                        if player is not None:
                            shot = (player.face_screenshot()
                                    if hasattr(player, "face_screenshot")
                                    else player.screenshot_page())
                        if shot:
                            break
                except Exception:
                    shot = ""
                emit(type="scan", reason="face", tip=msg[:200], image=shot)
        except Exception:  # noqa: BLE001
            pass

    handler.emit = _emit  # type: ignore[method-assign]
    logging.getLogger("superstar").addHandler(handler)


# ---------------------------------------------------------------- 验证码钩子 ----
def _captcha_hook(img: bytes, attempt: int, timeout: float):  # noqa: ANN001
    """自动识别失败后：把图推给前端弹窗，等当前登录会话自己的验证码队列回传。"""
    session = getattr(_LOGIN_TLS, "session", None)
    if session is None or session.cancel_event.is_set():
        return "", True
    emit(type="captcha", image=base64.b64encode(img).decode("ascii"),
         attempt=attempt, timeout=int(timeout), sessionId=session.id)
    try:
        value = session.captcha_q.get(timeout=timeout)
    except queue.Empty:
        return "", True
    if session.cancel_event.is_set():
        return "", True
    return value, False


# ---------------------------------------------------------------- UI 桥 ----
def _pump_ui(stop: threading.Event, enabled: dict | None = None) -> None:
    enabled = enabled or {}
    last: dict[str, tuple] = {}
    while not stop.wait(0.25):
        try:
            with ui_state.STATE.lock:
                snapshot = {k: dict(v) for k, v in ui_state.STATE.lanes.items()}
            for lane, st in snapshot.items():
                on = bool(enabled.get(lane, True))
                key = (st.get("title"), round(float(st.get("ratio") or 0), 3),
                       st.get("done"), st.get("fail"), st.get("pending"), on)
                if last.get(lane) == key:
                    continue
                last[lane] = key
                pending = st.get("pending")
                try:
                    pending = int(pending)
                except Exception:  # noqa: BLE001
                    pending = 0
                if pending < 0:
                    pending = 0          # -1 是"未设置"的内部值，别直接发给前端
                if not on:
                    # 没勾选的板块：明确告诉前端"未启用"，别显示成"等待中"
                    emit(type="lane", lane=lane, title="", ratio=0.0, done=0, fail=0,
                         pending=0, detail="", enabled=False)
                    continue
                emit(type="lane", lane=lane, title=st.get("title") or "",
                     ratio=float(st.get("ratio") or 0), done=st.get("done") or 0,
                     fail=st.get("fail") or 0, pending=pending,
                     detail=st.get("detail") or "", enabled=True)
        except Exception:  # noqa: BLE001
            continue


def _report_dict(rep) -> dict:  # noqa: ANN001
    try:
        return {"courses": [
            {"key": c.key, "title": c.title, "chapters_done": c.chapters_done,
             "video": c.video_done, "doc": c.doc_done, "book": c.book_done,
             "quiz": c.quiz_done, "elapsed": c.elapsed}
            for c in getattr(rep, "courses", [])
        ]}
    except Exception:  # noqa: BLE001
        return {}


def _login_error_text(exc: BaseException) -> str:
    """登录失败的展示文本：优先学习通/登录模块给出的原话，别叠内部类型名。"""
    msg = str(exc).strip()
    if not msg:
        return f"{type(exc).__name__}（无消息）"
    # LoginError 的消息本身就是「登录失败: 原因」这种可读形态
    if type(exc).__name__ == "LoginError":
        return msg
    return f"{type(exc).__name__}: {msg}"


# ---------------------------------------------------------------- 登录 ----
def do_check(config_text: str) -> None:
    """只用 cookie 校验登录态，不重新登录：给"代开任务前检查"用。"""
    try:
        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        with contextlib.ExitStack() as stack:
            if config_text.strip():
                td = stack.enter_context(tempfile.TemporaryDirectory(prefix="ss-check-"))
                tmp = Path(td) / "config.ini"
                tmp.write_text(config_text, encoding="utf-8")
                cfg = load(tmp)
            else:
                try:
                    cfg = load(None)
                except Exception:
                    cfg = Config()

            session = ChaoxingSession(cfg)
            info = Login(session, cfg).run(force=False) or {}
            name = info.get("name") or info.get("nick") or ""
            emit(type="check", ok=bool(name), name=name,
                 uid=session.s.cookies.get("_uid", ""))
    except Exception as exc:  # noqa: BLE001
        emit(type="check", ok=False, error=f"{type(exc).__name__}: {exc}")


def do_progress(course_key: str, config_text: str = "") -> None:
    """统计某门课还剩多少任务点（视频/文档/音频/其他），不做任何提交。"""
    try:
        from superstar.api import ChaoxingAPI
        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        with contextlib.ExitStack() as stack:
            # 用 Java 传来的 ini（里面有这个用户自己的账号/路径）；临时配置目录用完即清理
            if config_text.strip():
                td = stack.enter_context(tempfile.TemporaryDirectory(prefix="ss-prog-"))
                tmp = Path(td) / "config.ini"
                tmp.write_text(config_text, encoding="utf-8")
                cfg = load(tmp)
            else:
                try:
                    cfg = load(None)
                except Exception:
                    cfg = Config()
            session = ChaoxingSession(cfg)
            Login(session, cfg).run(force=False)   # 有 cookie 直接校验，没有就登录

            api = ChaoxingAPI(session, cfg)
            courses = api.list_courses()
            target = None
            for c in courses:
                if course_key and (c.key == course_key or course_key in c.key):
                    target = c
                    break
            if target is None:
                emit(type="progress", ok=False, error="没找到这门课")
                return

            chapters = api.list_chapters(target)
            stat = {"video": [0, 0], "document": [0, 0], "audio": [0, 0], "other": [0, 0]}
            for ch in chapters[:80]:
                try:
                    jobs = api.get_jobs(target, ch)
                except Exception:
                    continue
                for job in jobs:
                    kind = getattr(job, "kind", "other") or "other"
                    if kind not in stat:
                        kind = "other"
                    stat[kind][0] += 1
                    if not getattr(job, "passed", False):
                        stat[kind][1] += 1
            emit(type="progress", ok=True, course=target.title,
                 chapters=len(chapters),
                 video=stat["video"], document=stat["document"],
                 audio=stat["audio"], other=stat["other"])
    except Exception as exc:  # noqa: BLE001
        emit(type="progress", ok=False, error=f"{type(exc).__name__}: {exc}")


def do_courses(cookie_file: str = "") -> None:
    """拉“进行中的课程”，给前端做多选下拉。

    注意：这里可能没有 config.ini（服务端 CWD 是 backend/），
    所以拿不到配置时退回默认 Config，只覆盖 cookie 与账号。
    """
    try:
        from superstar.api import ChaoxingAPI
        from superstar.config import Config
        from superstar.http import ChaoxingSession

        try:
            cfg = load(None)
        except Exception:  # noqa: BLE001
            cfg = Config()
        if cookie_file:
            cfg.storage.cookie_file = Path(cookie_file)
            try:
                raw = json.loads(Path(cookie_file).read_text(encoding="utf-8"))
                cfg.account.username = raw.get("_username") or cfg.account.username
            except Exception:  # noqa: BLE001
                pass
        session = ChaoxingSession(cfg)
        api = ChaoxingAPI(session, cfg)
        # 双保险：即使运行到旧版/被改写的 core，也按 courseId 合并同课多班级（保留 clazzId 较大者）
        uniq = {}
        for c in api.list_courses():
            cur = uniq.get(c.course_id)
            if cur is None:
                uniq[c.course_id] = c
                continue
            try:
                newer = int(c.clazz_id) > int(cur.clazz_id)
            except Exception:  # noqa: BLE001
                newer = c.clazz_id > cur.clazz_id
            if newer:
                uniq[c.course_id] = c
        items = [{"key": c.key, "title": c.title} for c in uniq.values()]
        emit(type="courses", items=items)
    except BaseException as exc:  # noqa: BLE001
        emit(type="courses", items=[], error=str(exc)[:300])


def _watch_parent_process(parent_pid: int) -> None:
    """父 bridge 进程被 Java 强杀/意外退出时，登录子进程随之退出，避免成为孤儿继续占资源。"""
    if parent_pid <= 0:
        return
    if os.name == "nt":
        try:
            import ctypes
            kernel32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
            handle = kernel32.OpenProcess(0x00100000, False, parent_pid)  # SYNCHRONIZE
            if handle:
                kernel32.WaitForSingleObject(handle, 0xFFFFFFFF)
                os._exit(1)
                return
        except Exception:  # noqa: BLE001
            pass
    # POSIX（或上面的 Windows API 不可用时）：轮询父进程是否还在
    try:
        while True:
            time.sleep(1.0)
            if os.name != "nt" and os.getppid() != parent_pid:
                os._exit(1)
    except Exception:  # noqa: BLE001
        pass


def _login_worker_main(cookie_file: str, parent_pid: int = 0) -> int:
    """独立子进程入口：密码登录在子进程里执行，父进程超时后可强制结束整个子进程，不再遗留后台线程。"""
    try:
        from rich.console import Console
        from superstar import logger as _logger
        _logger._console = Console(quiet=True)
    except Exception:  # noqa: BLE001
        pass
    try:
        if parent_pid > 0:
            threading.Thread(target=_watch_parent_process, args=(parent_pid,), daemon=True).start()
        # 账号密码通过 stdin 首行 JSON 传入，不出现在进程命令行参数里
        first = sys.stdin.readline()
        cred = json.loads(first) if first else {}
        username = str(cred.get("username") or "")
        password = str(cred.get("password") or "")
        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        try:
            cfg = load(None)
        except Exception:  # noqa: BLE001
            cfg = Config()
        cfg.account.username = username
        cfg.account.password = password
        cfg.account.captcha_mode = "auto"
        cfg.storage.cookie_file = Path(cookie_file)

        def _worker_captcha(img: bytes, attempt: int, timeout: float):  # noqa: ANN001
            emit(type="captcha_request", image=base64.b64encode(img).decode("ascii"),
                 attempt=attempt, timeout=int(timeout))
            line = sys.stdin.readline()
            if not line:
                return "", True
            try:
                cmd = json.loads(line)
                return str(cmd.get("value") or ""), False
            except Exception:  # noqa: BLE001
                return "", True

        set_prompt_hook(_worker_captcha)
        emit(type="log", level="INFO", code="", msg=f"开始登录：{username}")
        session = ChaoxingSession(cfg)
        info = Login(session, cfg).run(force=True) or {}
        name = info.get("name") or info.get("nick") or info.get("uname") or username
        uid = session.s.cookies.get("_uid", "")
        cookies = {k: v for k, v in session.s.cookies.items()}
        emit(type="login", ok=True, name=name, username=username, uid=uid, cookies=cookies)
    except BaseException as exc:  # noqa: BLE001
        import traceback
        tb = traceback.format_exc().strip().splitlines()
        emit(type="login", ok=False, error=_login_error_text(exc),
             detail=" | ".join(tb[-4:])[:400] if tb else "",
             code=getattr(exc, "code", "E1002"))
    finally:
        try:
            sys.stdout.flush()
        except Exception:  # noqa: BLE001
            pass
    return 0


def do_login(username: str, password: str, login_id: str = "") -> None:
    """密码登录：使用独立 LoginSession + 独立登录子进程；超时/取消时真正结束子进程并清理临时目录。"""
    session = LoginSession("password", login_id)
    _register_login_session(session)
    proc: subprocess.Popen | None = None
    lines: "queue.Queue[str | None]" = queue.Queue()
    got_result = False
    timed_out = False
    try:
        cmd = [sys.executable, "-X", "utf8", str(Path(__file__).resolve()),
               "--login-worker", str(session.cookie_file), str(os.getpid())]
        env = os.environ.copy()
        env["SUPERSTAR_HOME"] = SUPERSTAR_DIR
        env["SUPERSTAR_LOGIN_SESSION"] = session.id
        creationflags = 0
        if os.name == "nt" and hasattr(subprocess, "CREATE_NO_WINDOW"):
            creationflags = subprocess.CREATE_NO_WINDOW  # type: ignore[attr-defined]
        proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                text=True, encoding="utf-8", errors="replace", bufsize=1, env=env,
                                creationflags=creationflags)
        assert proc.stdin is not None
        proc.stdin.write(json.dumps({"username": username, "password": password}, ensure_ascii=False) + "\n")
        proc.stdin.flush()
        with _SESSION_LOCK:
            _LOGIN_CHILD_PROCS.add(proc)

        def _reader() -> None:
            try:
                assert proc is not None and proc.stdout is not None
                for line in proc.stdout:
                    lines.put(line)
            except Exception:  # noqa: BLE001
                pass
            finally:
                lines.put(None)

        threading.Thread(target=_reader, name=f"login-reader-{session.id}", daemon=True).start()
        deadline = time.time() + LOGIN_TIMEOUT
        while True:
            if session.cancel_event.is_set():
                _kill_process_tree(proc)
                emit(type="login", ok=False, error="登录已取消", code="E1002")
                break
            remain = deadline - time.time()
            if remain <= 0:
                timed_out = True
                _kill_process_tree(proc)
                emit(type="login", ok=False,
                     error=f"登录超时：{LOGIN_TIMEOUT:g} 秒内学习通没有返回（可能卡在验证码或网络）",
                     detail="login watchdog timeout: child process killed", code="E1002")
                break
            try:
                line = lines.get(timeout=min(0.25, max(0.01, remain)))
            except queue.Empty:
                if proc.poll() is not None and lines.empty():
                    break
                continue
            if line is None:
                break
            try:
                evt = json.loads(line)
            except Exception:  # noqa: BLE001
                continue
            if evt.get("type") == "captcha_request":
                emit(type="captcha", image=evt.get("image") or "", attempt=evt.get("attempt", 1),
                     timeout=int(evt.get("timeout") or 120), sessionId=session.id)
                value = ""
                try:
                    wait = min(float(evt.get("timeout") or 120), max(0.1, deadline - time.time()))
                    value = session.captcha_q.get(timeout=wait)
                except queue.Empty:
                    value = ""
                if session.cancel_event.is_set():
                    _kill_process_tree(proc)
                    continue
                try:
                    assert proc.stdin is not None
                    proc.stdin.write(json.dumps({"value": value}, ensure_ascii=False) + "\n")
                    proc.stdin.flush()
                except Exception:  # noqa: BLE001
                    pass
                continue
            if evt.get("type") == "login":
                got_result = True
            emit(**evt)
        if proc.poll() is None and not timed_out and not session.cancel_event.is_set():
            try:
                proc.wait(timeout=2)
            except Exception:  # noqa: BLE001
                _kill_process_tree(proc)
        if not got_result and not timed_out and not session.cancel_event.is_set():
            emit(type="login", ok=False, error="登录进程异常退出，请重试", code="E1002")
    except BaseException as exc:  # noqa: BLE001
        emit(type="login", ok=False, error=_login_error_text(exc), code=getattr(exc, "code", "E1002"))
    finally:
        if proc is not None:
            if proc.poll() is None:
                _kill_process_tree(proc)
            for pipe in (proc.stdin, proc.stdout):
                try:
                    if pipe is not None:
                        pipe.close()
                except Exception:  # noqa: BLE001
                    pass
            with _SESSION_LOCK:
                _LOGIN_CHILD_PROCS.discard(proc)
        session.finished.set()
        _unregister_login_session(session)


# ---------------------------------------------------------------- 扩展登录：验证码 / 扫码 ----
def _new_extra_login(session: LoginSession, phone: str = ""):
    """为一次扩展登录创建独立配置与会话（cookie 文件放该 LoginSession 自己的临时目录）。"""
    from superstar.config import Config
    from superstar.extra_login import ExtraLogin

    try:
        cfg = load(None)
    except Exception:  # noqa: BLE001
        cfg = Config()
    cfg.account.username = phone
    cfg.account.password = ""
    cfg.account.captcha_mode = "auto"
    cfg.storage.cookie_file = session.cookie_file
    set_prompt_hook(_captcha_hook)
    return ExtraLogin(cfg), cfg


def do_sms_init(phone: str, login_id: str = "") -> None:
    """打开学习通验证码登录页，建立独立短信登录会话。"""
    # 有旧的默认短信会话时先取消并清理，避免会话互相覆盖
    old = _resolve_login_session("", "sms")
    if old is not None and not old.finished.is_set():
        old.cancel()
        _unregister_login_session(old)
    session = LoginSession("sms", login_id)
    _register_login_session(session)
    _LOGIN_TLS.session = session
    keep = False
    try:
        ex, _cfg = _new_extra_login(session, phone)
        session.ex = ex
        ok = ex.sms_init(phone)
        if not ok or session.cancel_event.is_set():
            emit(type="sms_ready", ok=False, error="无法打开学习通验证码登录页，请稍后重试")
            emit(type="login", ok=False, error="登录失败: 无法连接学习通验证码登录页", code="E1002")
            return
        session.ready.set()
        keep = True
        emit(type="sms_ready", ok=True, phone=phone)
        emit(type="log", level="INFO", code="", msg=f"验证码登录会话已就绪：{phone}")
    except BaseException as exc:  # noqa: BLE001
        import traceback
        session.ready.set()
        tb = traceback.format_exc().strip().splitlines()
        emit(type="sms_ready", ok=False, error=_login_error_text(exc))
        emit(type="login", ok=False, error=_login_error_text(exc),
             detail=" | ".join(tb[-3:])[:400], code=getattr(exc, "code", "E1002"))
    finally:
        _LOGIN_TLS.session = None
        if not keep:
            _unregister_login_session(session)


def do_sms_send(validate: str, session_id: str = "") -> None:
    """转发官方 /num/phonecode 发码请求（validate 由前端学习通官方验证组件产生）。"""
    try:
        session = _resolve_login_session(session_id, "sms")
        if session is None or session.closed or session.cancel_event.is_set():
            emit(type="sms", ok=False, message="登录会话尚未就绪，请重新点击「获取验证码」")
            return
        if not session.ready.wait(20) or session.ex is None:
            emit(type="sms", ok=False, message="登录会话尚未就绪，请重新点击「获取验证码」")
            return
        res = session.ex.sms_send(validate)
        emit(type="sms", ok=bool(res.get("ok")), message=str(res.get("message") or ""))
    except BaseException as exc:  # noqa: BLE001
        emit(type="sms", ok=False, message=_login_error_text(exc))


def do_sms_verify(code: str, session_id: str = "") -> None:
    """提交短信验证码登录；验证码错误时保留会话供用户重试，成功/致命失败后清理会话与临时目录。"""
    session = None
    try:
        session = _resolve_login_session(session_id, "sms")
        if session is None or session.closed or session.cancel_event.is_set():
            emit(type="sms_verify", ok=False, message="登录会话已失效，请返回重新获取验证码")
            return
        if not session.ready.wait(20) or session.ex is None:
            emit(type="sms_verify", ok=False, message="登录会话已失效，请返回重新获取验证码")
            return
        ex = session.ex
        res = ex.sms_verify(code)
        if res.get("ok"):
            emit(type="login", ok=True,
                 name=res.get("name") or ex.phone,
                 username=res.get("username") or ex.phone,
                 uid=res.get("uid") or "",
                 cookies=res.get("cookies") or {})
            _unregister_login_session(session)
        elif res.get("fatal"):
            emit(type="login", ok=False, error="登录失败: " + str(res.get("message") or "验证码登录失败"),
                 code="E1002")
            _unregister_login_session(session)
        else:
            emit(type="sms_verify", ok=False, message=str(res.get("message") or "验证码错误或已过期"))
    except BaseException as exc:  # noqa: BLE001
        emit(type="login", ok=False, error=_login_error_text(exc), code="E1002")
        if session is not None:
            _unregister_login_session(session)


def do_qr_login(login_id: str = "") -> None:
    """扫码登录：独立 LoginSession；循环可取消，成功/失败/超时都清理临时目录。"""
    session = LoginSession("qr", login_id)
    _register_login_session(session)
    _LOGIN_TLS.session = session
    try:
        ex, _cfg = _new_extra_login(session)
        session.ex = ex
        qr = ex.qr_start()
        if not qr.get("ok"):
            emit(type="login", ok=False, error="登录失败: " + str(qr.get("message") or "获取二维码失败"),
                 code="E1002")
            return
        emit(type="qr", ok=True, image=qr.get("image") or "", mime=qr.get("mime") or "image/png",
             tip=qr.get("tip") or "请使用学习通 APP 扫码登录")
        emit(type="log", level="INFO", code="", msg="扫码登录：等待使用学习通 APP 扫码…")
        started = time.time()
        last_state = ""
        while time.time() - started < 240 and not session.cancel_event.is_set():
            if session.cancel_event.wait(2.2):
                break
            data = ex.qr_poll()
            if not isinstance(data, dict) or not data:
                continue
            if data.get("status"):
                res = ex.qr_finish()
                if res.get("ok"):
                    emit(type="login", ok=True,
                         name=res.get("name") or "",
                         username="",
                         uid=res.get("uid") or "",
                         cookies=res.get("cookies") or {})
                else:
                    emit(type="login", ok=False,
                         error="登录失败: " + (res.get("error") or "扫码成功但会话校验失败"),
                         code="E1002")
                return
            typ = str(data.get("type") or "")
            if typ == "4":
                nick = str(data.get("nickname") or "")
                key = "4:" + nick
                if key != last_state:
                    last_state = key
                    emit(type="qr_status", status="scanned", nickname=nick,
                         uid=str(data.get("uid") or ""),
                         message="已扫码，请在手机学习通上点击确认登录")
            elif typ in ("2", "6"):
                reason = "二维码已过期" if typ == "2" else "已取消扫码"
                ref = ex.qr_refresh()
                if ref.get("ok"):
                    last_state = ""
                    emit(type="qr", ok=True, image=ref.get("image") or "", mime="image/png",
                         refreshed=True, tip=f"{reason}，二维码已刷新")
                elif typ == "2":
                    q = ex.qr_start()
                    if q.get("ok"):
                        last_state = ""
                        emit(type="qr", ok=True, image=q.get("image") or "", mime="image/png",
                             refreshed=True, tip=f"{reason}，二维码已刷新")
            elif typ == "7":
                emit(type="qr_status", status="error",
                     message=str(data.get("mes") or "扫码登录失败，请刷新二维码"))
                ref = ex.qr_refresh()
                if ref.get("ok"):
                    last_state = ""
                    emit(type="qr", ok=True, image=ref.get("image") or "", mime="image/png",
                         refreshed=True, tip="二维码已刷新，请重新扫码")
        if session.cancel_event.is_set():
            emit(type="login", ok=False, error="扫码登录已取消", code="E1002")
        else:
            emit(type="login", ok=False, error="扫码登录超时，请刷新二维码重试", code="E1002")
    except BaseException as exc:  # noqa: BLE001
        import traceback
        tb = traceback.format_exc().strip().splitlines()
        emit(type="login", ok=False, error=_login_error_text(exc),
             detail=" | ".join(tb[-3:])[:400], code=getattr(exc, "code", "E1002"))
    finally:
        _LOGIN_TLS.session = None
        session.finished.set()
        _unregister_login_session(session)


# ---------------------------------------------------------------- 跑一轮 ----
# ---------------------------------------------------------------- 跑一轮 ----
def run_once(config_text: str, task_id: str = "", execution_id: str = "",
             context: TaskExecutionContext | None = None) -> None:
    ctx = context or TaskExecutionContext(task_id, execution_id)
    task_id, execution_id = ctx.task_id, ctx.execution_id
    tmp = ctx.tmp_path
    ini = tmp / "config.ini"
    ini.write_text(config_text, encoding="utf-8")
    cfg = load(ini)
    # Java 每个任务注入的独立 profile 标识：即使 ini 里没写 profile_dir（或写了默认值），
    # 本次任务实际使用的 profile 也必须是 ROOT/data/<tag>，这样才能按任务精确回收 Chrome。
    _profile_tag = os.environ.get("SUPERSTAR_PROFILE", "").strip()
    if _profile_tag.startswith("chrome-profile-"):
        try:
            cfg.video.profile_dir = cfg.storage.data_dir / _profile_tag
        except Exception:  # noqa: BLE001
            pass
    setup(cfg.storage.log_dir, cfg.storage.log_level, False, 7)   # color=False 防 ANSI 污染
    # 日志级别遵循配置（默认 INFO）：正常业务只显示 INFO/WARN/ERROR 等；
    # 只有配置 log_level=DEBUG 时才会把 DEBUG 调试日志送往 Web 面板（仍显示为白色）。
    # Web 模式：不要往 stdout 打人看的横幅/进度条，也不要重复输出日志
    #   · Rich Console 置 quiet → 横幅与任何 console().print 都不再出现
    #   · 移除 stdout 日志 Handler → 只保留文件日志 + 我们的 JSON 事件（否则同一条日志会出现两次）
    try:
        import logging

        from rich.console import Console

        from superstar import logger as _logger

        _logger._console = Console(quiet=True)
        _root = logging.getLogger("superstar")
        for h in list(_root.handlers):
            if isinstance(h, logging.StreamHandler) and not isinstance(h, logging.FileHandler):
                _root.removeHandler(h)
    except Exception:  # noqa: BLE001
        pass
    os.environ["SUPERSTAR_NO_PROGRESS"] = "1"     # 进度条只在网页显示，日志里不要
    _attach_log_bridge()
    set_prompt_hook(_captcha_hook)

    emit(type="log", level="INFO", code="", msg=f"启动 {version_label()}")
    # 与 Java 的额度预占确认握手：真正开始执行前先发 TASK_STARTED，必须收到后端 ACK ok=true 才进入 Runner。
    # 没有 executionId 的旧式调用（手工调试 / 旧协议）保持兼容直接运行。
    if execution_id:
        emit(type="task_started", taskId=task_id, executionId=execution_id, protocolVersion=2)
        try:
            ack_timeout = float(os.environ.get("SUPERSTAR_START_ACK_TIMEOUT", "30") or 30)
        except Exception:  # noqa: BLE001
            ack_timeout = 30.0
        ack_result = ctx.wait_ack(max(1.0, ack_timeout))
        if ack_result is None:
            emit(type="task", status="failed", code="E_START_ACK_TIMEOUT",
                 error="未收到后端启动确认（额度预占未确认），任务未开始执行")
            ctx.cleanup()
            return
        if not ack_result:
            emit(type="task", status="failed", code="E_START_DENIED",
                 error="后端未确认任务启动（额度不足、预占失效或任务已取消）")
            ctx.cleanup()
            return
    stop = threading.Event()
    # 哪些板块这次真的启用了：前端据此把没勾的显示成"未启用"，而不是"等待中"
    enabled = {
        "video": bool(getattr(cfg.task, "do_video", True)),
        "doc": bool(getattr(cfg.task, "do_document", True) or getattr(cfg.task, "do_audio", True)),
        "quiz": bool(getattr(cfg.task, "do_quiz", False)),
        "hw": bool(getattr(cfg.task, "do_homework", False)),
    }
    threading.Thread(target=_pump_ui, args=(stop, enabled), daemon=True).start()
    try:
        rep = Runner(cfg).run()
        emit(type="task", status="finished", report=_report_dict(rep))
    except BaseException as exc:  # noqa: BLE001
        emit(type="task", status="failed",
             code=getattr(exc, "code", "E0000"), error=str(exc)[:500])
    finally:
        # 两种模式都没刷过的视频：一次性推给前端弹窗，提示用户自己播
        try:
            from superstar.tasks import MANUAL_QUEUE

            if MANUAL_QUEUE:
                emit(type="manual", items=list(MANUAL_QUEUE))
                emit(type="log", level="WARN", code="",
                     msg=f"{len(MANUAL_QUEUE)} 个视频用 api / browser 都没刷过，请手动播放")
        except Exception:  # noqa: BLE001
            pass
        stop.set()
        ctx.cleanup()
        # 一轮跑完就退出：否则父进程 reading stdin 会一直等，任务状态永远停在 RUNNING
        try:
            sys.stdout.flush()
        except Exception:  # noqa: BLE001
            pass
        os._exit(0)


def _task_worker_entry(ctx: TaskExecutionContext, config_text: str) -> None:
    try:
        run_once(config_text, ctx.task_id, ctx.execution_id, ctx)
    except BaseException as exc:  # noqa: BLE001
        try:
            emit(type="task", status="failed", code=getattr(exc, "code", "E0000"), error=str(exc)[:500])
            sys.stdout.flush()
        except Exception:  # noqa: BLE001
            pass
        ctx.cleanup()
        os._exit(0)


def _shutdown_login_resources() -> None:
    """停止/退出时取消所有登录会话并结束登录子进程，清理 bridge 创建的临时目录。"""
    with _SESSION_LOCK:
        sessions = list(_LOGIN_SESSIONS.values())
        procs = list(_LOGIN_CHILD_PROCS)
    for s in sessions:
        s.cancel()
    for p in procs:
        try:
            if p.poll() is None:
                _kill_process_tree(p)
        except Exception:  # noqa: BLE001
            pass
    for s in sessions:
        s.finished.set()
        _unregister_login_session(s)
    _cleanup_all_temp_dirs()


def main() -> int:
    global _WORKER, _CURRENT_TASK

    # 预热 OCR：ddddocr 在子线程里初始化会偶发死锁，趁主线程先加载好
    try:
        from superstar import captcha as _cap

        _name = _cap.warmup()
        emit(type="log", level="INFO", code="",
             msg=f"OCR 预热完成（{_name or '无可用引擎，将转人工'}）")
    except Exception as _e:  # noqa: BLE001
        emit(type="log", level="WARN", code="", msg=f"OCR 预热失败（将转人工）: {_e}")

    emit(type="hello", version=version_label(), protocolVersion=2)
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            cmd = json.loads(line)
        except ValueError:
            continue
        action = cmd.get("cmd")

        _reap_login_sessions()
        if action == "captcha":
            sid = str(cmd.get("sessionId") or cmd.get("loginId") or "")
            sess = _resolve_login_session(sid)
            if sess is not None and not sess.closed:
                sess.captcha_q.put(str(cmd.get("value") or ""))
        elif action == "start":
            # 安全试跑：dry=true 时核心只走链路不上报
            if cmd.get("dry"):
                os.environ["SUPERSTAR_DRY"] = "1"
            else:
                os.environ.pop("SUPERSTAR_DRY", None)
            if _WORKER is not None and _WORKER.is_alive():
                emit(type="log", level="WARN", code="", msg="已有任务在跑，忽略 start")
                continue
            ctx = TaskExecutionContext(str(cmd.get("taskId") or ""), str(cmd.get("executionId") or ""))
            with _CURRENT_TASK_LOCK:
                _CURRENT_TASK = ctx
            _WORKER = threading.Thread(target=_task_worker_entry,
                                       args=(ctx, str(cmd.get("config") or "")), daemon=True)
            _WORKER.start()
        elif action == "start_ack":
            with _CURRENT_TASK_LOCK:
                ctx = _CURRENT_TASK
            if ctx is not None:
                ctx.acknowledge(str(cmd.get("taskId") or ""), str(cmd.get("executionId") or ""), bool(cmd.get("ok")))
        elif action == "check":
            threading.Thread(target=do_check, args=(str(cmd.get("config") or ""),),
                             daemon=True).start()
        elif action == "progress":
            threading.Thread(target=do_progress,
                             args=(str(cmd.get("courseKey") or ""),
                                   str(cmd.get("config") or "")), daemon=True).start()
        elif action == "courses":
            threading.Thread(target=do_courses,
                             args=(str(cmd.get("cookie_file") or ""),), daemon=True).start()
        elif action == "login":
            lid = str(cmd.get("loginId") or cmd.get("sessionId") or "")
            threading.Thread(target=do_login,
                             args=(str(cmd.get("username") or ""),
                                   str(cmd.get("password") or ""),
                                   lid), daemon=True).start()
        elif action == "login_sms_start":
            threading.Thread(target=do_sms_init,
                             args=(str(cmd.get("phone") or "").strip(),
                                   str(cmd.get("loginId") or cmd.get("sessionId") or "")), daemon=True).start()
        elif action == "sms_send":
            threading.Thread(target=do_sms_send,
                             args=(str(cmd.get("validate") or ""),
                                   str(cmd.get("sessionId") or cmd.get("loginId") or "")), daemon=True).start()
        elif action == "sms_verify":
            threading.Thread(target=do_sms_verify,
                             args=(str(cmd.get("code") or ""),
                                   str(cmd.get("sessionId") or cmd.get("loginId") or "")), daemon=True).start()
        elif action == "qr_login":
            threading.Thread(target=do_qr_login,
                             args=(str(cmd.get("loginId") or cmd.get("sessionId") or ""),),
                             daemon=True).start()
        elif action == "deny":
            # 管理员禁用板块：只停对应泳道，其它继续跑
            try:
                from superstar.control import CONTROL

                mods = [str(m).strip().lower() for m in (cmd.get("modules") or [])]
                now = CONTROL.deny(mods)
                emit(type="log", level="WARN", code="",
                     msg="管理员禁用板块: 实际生效=" + (",".join(sorted(now)) or "无"))
            except Exception as exc:  # noqa: BLE001
                emit(type="log", level="WARN", code="", msg=f"deny 指令失败: {exc}")
        elif action == "stop":
            emit(type="log", level="WARN", code="", msg="收到停止指令，进程退出")
            _shutdown_login_resources()
            return 0
    _shutdown_login_resources()
    return 0


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--login-worker":
        _ppid = int(sys.argv[3]) if len(sys.argv) >= 4 and sys.argv[3].isdigit() else 0
        raise SystemExit(_login_worker_main(sys.argv[2], _ppid))
    raise SystemExit(main())
