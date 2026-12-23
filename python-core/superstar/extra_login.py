"""学习通官方登录扩展：手机验证码登录 / 扫码登录。

密码登录逻辑仍在 login.py；这里只负责两条官方网页登录流程，登录成功后的
会话校验、用户信息获取与 cookie 导出复用 login.Login._verify()。
"""
from __future__ import annotations

import base64
import json
import re
from typing import Any
from urllib.parse import quote

from . import endpoints as ep
from .config import Config
from .crypto import aes_encrypt
from .http import ChaoxingSession
from .logger import get

log = get("login")

_PASSPORT = ep.PASSPORT
_REFER = "https://i.chaoxing.com"
_SMS_PAGE = (
    f"{_PASSPORT}/login?loginType=2&newversion=true&fid=-1"
    f"&refer={quote(_REFER, safe='')}"
)
_QR_PAGE = (
    f"{_PASSPORT}/login?loginType=3&newversion=true&fid=-1"
    f"&refer={quote(_REFER, safe='')}"
)
_AJAX = {
    "Accept": "application/json, text/javascript, */*; q=0.01",
    "X-Requested-With": "XMLHttpRequest",
}


def _hidden_value(html: str, field_id: str) -> str:
    """从 <input ... id="uuid" ... value="..."> 里取值（不依赖属性先后顺序）。"""
    for tag in re.findall(r"<input\b[^>]*>", html or "", flags=re.I):
        if not re.search(r'id\s*=\s*["\']' + re.escape(field_id) + r'["\']', tag, re.I):
            continue
        m = re.search(r'value\s*=\s*["\']([^"\']*)["\']', tag, re.I)
        if m:
            return m.group(1).strip()
    return ""


def _json_or_text(resp: Any) -> Any:
    try:
        return resp.json()
    except Exception:  # noqa: BLE001
        return {"raw": (response_text(resp) or "")[:500]}


def response_text(resp: Any) -> str:
    try:
        return resp.text or ""
    except Exception:  # noqa: BLE001
        return ""


class ExtraLogin:
    """一次独立的扩展登录会话（进程内保存 JSESSIONID，跨请求保持）。"""

    def __init__(self, cfg: Config):
        self.cfg = cfg
        self.session = ChaoxingSession(cfg)
        self.s = self.session.s
        self.phone = ""
        self.countrycode = "86"
        self.fid = (cfg.account.school_id or "-1").strip() or "-1"
        self.qr_uuid = ""
        self.qr_enc = ""
        self.qr_image_bytes = b""
        # 延迟导入避免与 login.py 的模块级导入形成环路
        from .login import Login

        self.verifier = Login(self.session, cfg)

    # ------------------------------------------------------------------ 公共 ----
    def _finish(self, username: str = "") -> dict[str, Any]:
        """官方流程返回成功后：校验会话、取用户名与 cookies。"""
        ok = False
        info: dict[str, Any] = {}
        try:
            ok = bool(self.verifier._verify())
            info = self.verifier.result or {}
        except Exception as exc:  # noqa: BLE001
            log.warning("扩展登录会话校验异常: %s", exc)
        uid = str(self.s.cookies.get("_uid", "") or "")
        if not ok and uid:
            # 与 password 登录一致：校验页偶发异常但拿到 _uid 也视为会话已建立
            ok = True
        name = str(info.get("name") or info.get("nick") or info.get("uname") or "")
        cookies = {k: v for k, v in self.s.cookies.items()}
        return {
            "ok": bool(ok and (uid or name)),
            "username": username,
            "name": name or username,
            "uid": uid,
            "cookies": cookies,
            "error": "" if (ok and (uid or name)) else (self.verifier.last_reason or "会话校验失败"),
        }

    # ------------------------------------------------------------------ 短信 ----
    def sms_init(self, phone: str, countrycode: str = "86") -> bool:
        """建立同会话 cookie（JSESSIONID/route），后续发码与验证码登录复用。"""
        self.phone = (phone or "").strip()
        self.countrycode = (countrycode or "86").strip() or "86"
        try:
            r = self.s.get(
                _SMS_PAGE,
                headers={
                    "User-Agent": self.cfg.network.user_agent,
                    "Referer": f"{_PASSPORT}/",
                    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                },
                timeout=self.cfg.network.timeout,
            )
            log.debug("短信登录页: HTTP %s, cookies=%s", r.status_code,
                      [c.name for c in self.s.cookies])
            return r.status_code == 200
        except Exception as exc:  # noqa: BLE001
            log.warning("打开短信登录页失败: %s", exc)
            return False

    def sms_send(self, validate: str) -> dict[str, Any]:
        """调用官方 /num/phonecode 发短信。validate 来自学习通官方点选验证组件。"""
        validate = (validate or "").strip()
        if not self.phone:
            return {"ok": False, "message": "手机号为空，请重新开始验证码登录"}
        if not validate:
            return {"ok": False, "message": "请先完成学习通安全验证，再获取验证码"}
        headers = {
            "User-Agent": self.cfg.network.user_agent,
            "Referer": _SMS_PAGE,
            "Accept": "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With": "XMLHttpRequest",
        }
        # 先查官方发送上限（返回 alert 表示今日超限）；查不到不拦，继续发码
        try:
            lim = self.s.post(
                f"{_PASSPORT}/num/booleanCode",
                params={"key": self.phone, "type": "1"},
                headers=headers,
                timeout=self.cfg.network.timeout,
            )
            if "alert" in (lim.text or "").strip().lower():
                return {"ok": False, "message": "发送失败，超出今日短信发送上限"}
        except Exception as exc:  # noqa: BLE001
            log.debug("短信发送上限检查失败（忽略）: %s", exc)
        params = {
            "phone": self.phone,
            "code": "",
            "type": "1",
            "needcode": "false",
            "countrycode": self.countrycode,
            "validate": validate,
            "fid": self.fid,
        }
        try:
            r = self.s.get(
                ep.LOGIN_SMS_SEND,
                params=params,
                headers=headers,
                timeout=self.cfg.network.timeout,
            )
        except Exception as exc:  # noqa: BLE001
            return {"ok": False, "message": f"发送验证码请求失败: {exc}"}
        js = _json_or_text(r)
        if isinstance(js, dict) and js.get("result"):
            return {"ok": True, "message": str(js.get("msg") or "验证码已发送，请注意查收")}
        msg = ""
        if isinstance(js, dict):
            msg = str(js.get("msg") or js.get("message") or js.get("error") or "")
        if not msg:
            if r.status_code != 200:
                msg = f"发送验证码失败（HTTP {r.status_code}）"
            elif isinstance(js, dict) and js.get("raw"):
                msg = "学习通返回异常，请稍后重试或使用密码登录"
            else:
                msg = "发送验证码失败，请稍后重试"
        if "验证串" in msg or "验证" in msg and "为空" in msg:
            msg = "学习通安全验证已失效，请重新点击「获取验证码」"
        return {"ok": False, "message": msg}

    def sms_verify(self, code: str) -> dict[str, Any]:
        """官方 /fanyaloginbycode：verCode 用网页同款 AES 加密后提交。"""
        code = re.sub(r"\s+", "", str(code or ""))
        if not self.phone:
            return {"ok": False, "message": "手机号为空，请重新开始验证码登录", "fatal": True}
        if not code:
            return {"ok": False, "message": "请输入手机验证码"}
        data = {
            "fid": self.fid,
            "uname": self.phone,
            # 与官方 login.js 完全一致：先 encodeURIComponent(AES(code))，表单提交时再编码一次
            "verCode": quote(aes_encrypt(code), safe=""),
            "refer": _REFER,
            "doubleFactorLogin": "0",
            "independentNameId": "0",
            "countrycode": self.countrycode,
        }
        headers = {
            "User-Agent": self.cfg.network.user_agent,
            "Referer": _SMS_PAGE,
            "Accept": "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With": "XMLHttpRequest",
            "Origin": _PASSPORT,
            "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
        }
        try:
            r = self.s.post(ep.LOGIN_SMS_BY_CODE, data=data, headers=headers,
                            timeout=self.cfg.network.timeout)
        except Exception as exc:  # noqa: BLE001
            return {"ok": False, "message": f"登录请求失败: {exc}", "fatal": True}
        js = _json_or_text(r)
        if not isinstance(js, dict):
            return {"ok": False, "message": "学习通返回异常，请稍后重试", "fatal": True}
        if not js.get("status"):
            msg = str(js.get("msg2") or js.get("msg") or js.get("message") or "")
            return {"ok": False, "message": msg or "验证码错误或已过期，请重新获取"}
        if js.get("containTwoFactorLogin") or js.get("twoFactorLoginPCUrl"):
            return {"ok": False, "message": "该账号需要额外二次验证，暂不支持自动完成，请使用密码登录", "fatal": True}
        res = self._finish(self.phone)
        if res.get("ok"):
            log.info("手机验证码登录通过: %s", res.get("name") or self.phone)
        else:
            res["message"] = res.get("error") or "登录成功但会话校验失败"
        return res

    # ------------------------------------------------------------------ 扫码 ----
    def _qr_tokens_from_page(self, html: str) -> bool:
        self.qr_uuid = _hidden_value(html, "uuid")
        self.qr_enc = _hidden_value(html, "enc")
        return bool(self.qr_uuid and self.qr_enc)

    def _qr_refresh_tokens(self) -> bool:
        headers = {
            "User-Agent": self.cfg.network.user_agent,
            "Referer": _QR_PAGE,
            "Accept": "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With": "XMLHttpRequest",
        }
        try:
            r = self.s.post(ep.LOGIN_QR_REFRESH, headers=headers, timeout=self.cfg.network.timeout)
            js = _json_or_text(r)
        except Exception as exc:  # noqa: BLE001
            log.debug("刷新二维码 token 失败: %s", exc)
            return False
        if isinstance(js, dict) and js.get("uuid") and js.get("enc"):
            self.qr_uuid = str(js["uuid"])
            self.qr_enc = str(js["enc"])
            return True
        return False

    def _qr_fetch_image(self) -> bytes:
        if not self.qr_uuid:
            return b""
        headers = {
            "User-Agent": self.cfg.network.user_agent,
            "Referer": _QR_PAGE,
            "Accept": "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
        }
        try:
            r = self.s.get(
                ep.LOGIN_QR_CREATE,
                params={"uuid": self.qr_uuid, "fid": self.fid},
                headers=headers,
                timeout=self.cfg.network.timeout,
            )
            if r.status_code == 200 and r.content and len(r.content) > 200:
                self.qr_image_bytes = r.content
                return r.content
        except Exception as exc:  # noqa: BLE001
            log.debug("获取二维码图片失败: %s", exc)
        return b""

    def qr_start(self) -> dict[str, Any]:
        """打开扫码登录页拿 uuid/enc → 取官方二维码图片。"""
        try:
            r = self.s.get(
                _QR_PAGE,
                headers={
                    "User-Agent": self.cfg.network.user_agent,
                    "Referer": f"{_PASSPORT}/",
                    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                },
                timeout=self.cfg.network.timeout,
            )
            html = r.text or ""
        except Exception as exc:  # noqa: BLE001
            return {"ok": False, "message": f"打开扫码登录页失败: {exc}"}
        if not self._qr_tokens_from_page(html) and not self._qr_refresh_tokens():
            return {"ok": False, "message": "未获取到学习通扫码登录凭证（可能站点改版）"}
        img = self._qr_fetch_image()
        if not img:
            # token 可能过期，刷新一次再取图
            if self._qr_refresh_tokens():
                img = self._qr_fetch_image()
        if not img:
            return {"ok": False, "message": "获取登录二维码失败，请稍后重试"}
        return {
            "ok": True,
            "image": base64.b64encode(img).decode("ascii"),
            "mime": "image/png",
            "tip": "请使用学习通 APP 扫码登录",
        }

    def qr_refresh(self) -> dict[str, Any]:
        """二维码过期/取消后刷新 token 与图片。"""
        if not self._qr_refresh_tokens():
            return {"ok": False, "message": "刷新二维码失败"}
        img = self._qr_fetch_image()
        if not img:
            return {"ok": False, "message": "刷新二维码图片失败"}
        return {
            "ok": True,
            "image": base64.b64encode(img).decode("ascii"),
            "mime": "image/png",
        }

    def qr_poll(self) -> dict[str, Any]:
        """调用官方 /getauthstatus/v2 查扫码状态。"""
        headers = {
            "User-Agent": self.cfg.network.user_agent,
            "Referer": _QR_PAGE,
            "Accept": "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With": "XMLHttpRequest",
        }
        data = {
            "enc": self.qr_enc,
            "uuid": self.qr_uuid,
            "doubleFactorLogin": "0",
            "forbidotherlogin": "0",
        }
        try:
            r = self.s.post(ep.LOGIN_QR_STATUS, data=data, headers=headers,
                            timeout=self.cfg.network.timeout)
            js = r.json()
            return js if isinstance(js, dict) else {"status": False, "type": "7", "mes": "返回异常"}
        except Exception as exc:  # noqa: BLE001
            log.debug("二维码状态查询失败: %s", exc)
            return {}

    def qr_finish(self) -> dict[str, Any]:
        """扫码确认成功后校验会话；此时 s 的 cookie jar 应已收到 _uid 等登录 cookie。"""
        return self._finish("")
