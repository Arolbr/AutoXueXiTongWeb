import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")
s = p.read_text(encoding="utf-8")

old = '''def _puid(session: Any) -> str:
    for name in ("_uid", "puid"):
        try:
            v = session.s.cookies.get(name)
            if v:
                return str(v)
        except Exception:  # noqa: BLE001
            pass
    return ""'''

new = '''def _cookies_of(session: Any):
    """兼容两种会话：requests.Session（cookies 直接在对象上）与项目包装（在 .s 上）。"""
    try:
        jar = getattr(session, "s", None)
        if jar is not None and hasattr(jar, "cookies"):
            return jar.cookies
    except Exception:  # noqa: BLE001
        pass
    return getattr(session, "cookies", None)


def _puid(session: Any) -> str:
    jar = _cookies_of(session)
    if jar is None:
        return ""
    for name in ("_uid", "UID", "puid", "id"):
        try:
            v = jar.get(name)
            if v:
                return str(v)
        except Exception:  # noqa: BLE001
            pass
    # 某些 cookie jar 需要按域名取
    try:
        for item in jar:
            if getattr(item, "name", "") in ("_uid", "UID"):
                return str(item.value)
    except Exception:  # noqa: BLE001
        pass
    return ""'''

assert old in s, "puid anchor missing"
s = s.replace(old, new, 1)
p.write_text(s, encoding="utf-8")
print("puid 提取已兼容两种会话")
