import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\faceapi.py")
s = p.read_text(encoding="utf-8")

if "_plain" not in s:
    s = s.replace('def _session_of(api: Any):',
'''UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")


def _plain(api: Any):
    """独立的 requests 会话：复用 cookie，但不走代理、不带项目里的重试逻辑。

    CxKitty 就是这么干的——直连，最省事，也最不容易卡住。
    """
    try:
        import requests
        from requests.cookies import RequestsCookieJar

        rs = requests.Session()
        rs.trust_env = False          # 忽略系统/环境变量代理
        src = _session_of(api)
        jar = RequestsCookieJar()
        try:
            for k, v in (src.s.cookies.items() if src is not None else []):
                try:
                    jar.set(k, v, domain=".chaoxing.com", path="/")
                except Exception:  # noqa: BLE001
                    pass
        except Exception:  # noqa: BLE001
            pass
        rs.cookies.update(jar)
        rs.headers.update({"User-Agent": UA, "Referer": "https://mooc1.chaoxing.com/"})
        return rs
    except Exception as exc:  # noqa: BLE001
        log.warning("构建独立会话失败: %s", exc)
        return None


def _session_of(api: Any):''', 1)

    # 用独立会话替换原 session
    s = s.replace('''    session = _session_of(api)
    if session is None:''',
'''    session = _plain(api)
    if session is None:''', 1)

    # 打印 token 响应，便于定位
    s = s.replace('''        token = (r.json() or {}).get("_token")''',
'''        log.info("人脸: token 接口返回 %s (%.1fs) %s", r.status_code, 0.0, r.text[:120])
        token = (r.json() or {}).get("_token")''', 1)

p.write_text(s, encoding="utf-8")
print("faceapi 改用独立 requests 会话")
