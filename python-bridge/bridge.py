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
import json
import pathlib
import os
import queue
import sys
import tempfile
import threading
import time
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
_CAPTCHA_Q: "queue.Queue[str]" = queue.Queue()
_WORKER: threading.Thread | None = None
_ACK_LOCK = threading.Lock()
_ACK_EVENT = threading.Event()
_ACK_EXECUTION = ""
_ACK_OK = False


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
    """自动识别失败后：把图推给前端弹窗，等用户回传。"""
    emit(type="captcha", image=base64.b64encode(img).decode("ascii"),
         attempt=attempt, timeout=int(timeout))
    try:
        value = _CAPTCHA_Q.get(timeout=timeout)
    except queue.Empty:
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
        import tempfile as _tf

        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        if config_text.strip():
            tmp = pathlib.Path(_tf.mkdtemp(prefix="ss-check-")) / "config.ini"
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

        # 用 Java 传来的 ini（里面有这个用户自己的账号/路径），别再读本目录的 config.ini
        if config_text.strip():
            import tempfile as _tf

            tmp = pathlib.Path(_tf.mkdtemp(prefix="ss-prog-")) / "config.ini"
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


def do_login(username: str, password: str) -> None:
    """直接用学习通账号登录，返回用户名与 cookie 归属（与学习通同一套逻辑）。"""
    try:
        from superstar.config import Config
        from superstar.http import ChaoxingSession
        from superstar.login import Login

        try:
            cfg = load(None)
        except Exception:            # 服务端 CWD 没有 config.ini，用默认配置
            cfg = Config()
        cfg.account.username = username
        cfg.account.password = password
        # 网页登录：验证码先自动识别（ddddocr），识别不出来再弹窗让人输
        cfg.account.captcha_mode = "auto"
        cfg.storage.cookie_file = Path(tempfile.mkdtemp(prefix="ss-login-")) / "cookies.json"

        # 关键：把"验证码"接到网页弹窗上，否则需要验证码时会卡在控制台输入
        set_prompt_hook(_captcha_hook)
        emit(type="log", level="INFO", code="", msg=f"开始登录：{username}")
        session = ChaoxingSession(cfg)
        # 登录看门狗：110 秒还没结果就明确报错，别让前端干等
        import threading as _th

        _box: dict = {}

        def _do() -> None:
            try:
                _box["info"] = Login(session, cfg).run(force=True) or {}
            except BaseException as _e:  # noqa: BLE001
                _box["err"] = _e

        _t = _th.Thread(target=_do, daemon=True)
        _t.start()
        _t.join(110)
        if _t.is_alive():
            emit(type="login", ok=False,
                 error="登录超时：110 秒内学习通没有返回（可能卡在验证码或网络）",
                 detail="login watchdog timeout", code="E1002")
            return
        if "err" in _box:
            raise _box["err"]
        info = _box.get("info") or {}
        name = info.get("name") or info.get("nick") or info.get("uname") or username
        uid = session.s.cookies.get("_uid", "")
        cookies = {k: v for k, v in session.s.cookies.items()}
        emit(type="login", ok=True, name=name, username=username, uid=uid, cookies=cookies)
    except BaseException as exc:  # noqa: BLE001
        import traceback

        tb = traceback.format_exc().strip().splitlines()
        detail = " | ".join(tb[-4:])[:400] if tb else ""
        emit(type="login", ok=False,
             error=_login_error_text(exc),
             detail=detail,
             code=getattr(exc, "code", "E1002"))


# ---------------------------------------------------------------- 扩展登录：验证码 / 扫码 ----
_SMS_STATE: dict = {"ex": None, "ready": threading.Event()}


def _new_extra_login(phone: str = ""):
    """为一次扩展登录创建独立配置与会话（cookie 文件放临时目录，不碰本地缓存）。"""
    from superstar.config import Config
    from superstar.extra_login import ExtraLogin

    try:
        cfg = load(None)
    except Exception:  # noqa: BLE001
        cfg = Config()
    cfg.account.username = phone
    cfg.account.password = ""
    cfg.account.captcha_mode = "auto"
    cfg.storage.cookie_file = Path(tempfile.mkdtemp(prefix="ss-login-")) / "cookies.json"
    set_prompt_hook(_captcha_hook)
    return ExtraLogin(cfg), cfg


def do_sms_init(phone: str) -> None:
    """打开学习通验证码登录页，建立 JSESSIONID/route 会话。"""
    _SMS_STATE["ready"].clear()
    _SMS_STATE["ex"] = None
    try:
        ex, _cfg = _new_extra_login(phone)
        ok = ex.sms_init(phone)
        if not ok:
            emit(type="sms_ready", ok=False, error="无法打开学习通验证码登录页，请稍后重试")
            emit(type="login", ok=False, error="登录失败: 无法连接学习通验证码登录页", code="E1002")
            return
        _SMS_STATE["ex"] = ex
        _SMS_STATE["ready"].set()
        emit(type="sms_ready", ok=True, phone=phone)
        emit(type="log", level="INFO", code="", msg=f"验证码登录会话已就绪：{phone}")
    except BaseException as exc:  # noqa: BLE001
        import traceback

        _SMS_STATE["ready"].set()
        tb = traceback.format_exc().strip().splitlines()
        emit(type="sms_ready", ok=False, error=_login_error_text(exc))
        emit(type="login", ok=False, error=_login_error_text(exc),
             detail=" | ".join(tb[-3:])[:400], code=getattr(exc, "code", "E1002"))


def do_sms_send(validate: str) -> None:
    """转发官方 /num/phonecode 发码请求（validate 由前端学习通官方验证组件产生）。"""
    try:
        if not _SMS_STATE["ready"].wait(20) or _SMS_STATE["ex"] is None:
            emit(type="sms", ok=False, message="登录会话尚未就绪，请重新点击「获取验证码」")
            return
        res = _SMS_STATE["ex"].sms_send(validate)
        emit(type="sms", ok=bool(res.get("ok")), message=str(res.get("message") or ""))
    except BaseException as exc:  # noqa: BLE001
        emit(type="sms", ok=False, message=_login_error_text(exc))


def do_sms_verify(code: str) -> None:
    """提交短信验证码登录；验证码错误时保留会话供用户重试。"""
    try:
        if not _SMS_STATE["ready"].wait(20) or _SMS_STATE["ex"] is None:
            emit(type="sms_verify", ok=False, message="登录会话已失效，请返回重新获取验证码")
            return
        ex = _SMS_STATE["ex"]
        res = ex.sms_verify(code)
        if res.get("ok"):
            emit(type="login", ok=True,
                 name=res.get("name") or ex.phone,
                 username=res.get("username") or ex.phone,
                 uid=res.get("uid") or "",
                 cookies=res.get("cookies") or {})
        elif res.get("fatal"):
            emit(type="login", ok=False, error="登录失败: " + str(res.get("message") or "验证码登录失败"),
                 code="E1002")
        else:
            emit(type="sms_verify", ok=False, message=str(res.get("message") or "验证码错误或已过期"))
    except BaseException as exc:  # noqa: BLE001
        emit(type="login", ok=False, error=_login_error_text(exc), code="E1002")


def do_qr_login() -> None:
    """扫码登录：推送官方二维码图片 → 轮询 getauthstatus/v2 → 成功后回传 cookies。"""
    import time as _t

    try:
        ex, _cfg = _new_extra_login("")
        qr = ex.qr_start()
        if not qr.get("ok"):
            emit(type="login", ok=False, error="登录失败: " + str(qr.get("message") or "获取二维码失败"),
                 code="E1002")
            return
        emit(type="qr", ok=True, image=qr.get("image") or "", mime=qr.get("mime") or "image/png",
             tip=qr.get("tip") or "请使用学习通 APP 扫码登录")
        emit(type="log", level="INFO", code="", msg="扫码登录：等待使用学习通 APP 扫码…")
        started = _t.time()
        last_state = ""
        while _t.time() - started < 240:
            _t.sleep(2.2)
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
        emit(type="login", ok=False, error="扫码登录超时，请刷新二维码重试", code="E1002")
    except BaseException as exc:  # noqa: BLE001
        import traceback

        tb = traceback.format_exc().strip().splitlines()
        emit(type="login", ok=False, error=_login_error_text(exc),
             detail=" | ".join(tb[-3:])[:400], code=getattr(exc, "code", "E1002"))


# ---------------------------------------------------------------- 跑一轮 ----
def run_once(config_text: str, task_id: str = "", execution_id: str = "") -> None:
    tmp = Path(tempfile.mkdtemp(prefix="superstar-"))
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
        if not _ACK_EVENT.wait(timeout=max(1.0, ack_timeout)):
            emit(type="task", status="failed", code="E_START_ACK_TIMEOUT",
                 error="未收到后端启动确认（额度预占未确认），任务未开始执行")
            return
        with _ACK_LOCK:
            ack_ok = _ACK_OK and _ACK_EXECUTION == execution_id
        if not ack_ok:
            emit(type="task", status="failed", code="E_START_DENIED",
                 error="后端未确认任务启动（额度不足、预占失效或任务已取消）")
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
        # 一轮跑完就退出：否则父进程 reading stdin 会一直等，任务状态永远停在 RUNNING
        try:
            sys.stdout.flush()
        except Exception:  # noqa: BLE001
            pass
        os._exit(0)


def main() -> int:
    global _WORKER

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

        if action == "captcha":
            _CAPTCHA_Q.put(str(cmd.get("value") or ""))
        elif action == "start":
            # 安全试跑：dry=true 时核心只走链路不上报
            if cmd.get("dry"):
                os.environ["SUPERSTAR_DRY"] = "1"
            else:
                os.environ.pop("SUPERSTAR_DRY", None)
            if _WORKER is not None and _WORKER.is_alive():
                emit(type="log", level="WARN", code="", msg="已有任务在跑，忽略 start")
                continue
            global _ACK_EXECUTION, _ACK_OK
            with _ACK_LOCK:
                _ACK_EXECUTION = str(cmd.get("executionId") or "")
                _ACK_OK = False
                _ACK_EVENT.clear()
            _WORKER = threading.Thread(target=run_once,
                                       args=(str(cmd.get("config") or ""),
                                             str(cmd.get("taskId") or ""),
                                             str(cmd.get("executionId") or "")), daemon=True)
            _WORKER.start()
        elif action == "start_ack":
            with _ACK_LOCK:
                if str(cmd.get("executionId") or "") == _ACK_EXECUTION:
                    _ACK_OK = bool(cmd.get("ok"))
                    _ACK_EVENT.set()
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
            threading.Thread(target=do_login,
                             args=(str(cmd.get("username") or ""),
                                   str(cmd.get("password") or "")), daemon=True).start()
        elif action == "login_sms_start":
            threading.Thread(target=do_sms_init,
                             args=(str(cmd.get("phone") or "").strip(),), daemon=True).start()
        elif action == "sms_send":
            threading.Thread(target=do_sms_send,
                             args=(str(cmd.get("validate") or ""),), daemon=True).start()
        elif action == "sms_verify":
            threading.Thread(target=do_sms_verify,
                             args=(str(cmd.get("code") or ""),), daemon=True).start()
        elif action == "qr_login":
            threading.Thread(target=do_qr_login, daemon=True).start()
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
            return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
