import pathlib
import re

ROOT_S = pathlib.Path(r"R:\SuperStar")

# DEVLOG 残留的手机号
p = ROOT_S / "docs/DEVLOG.md"
s = p.read_text(encoding="utf-8")
s = re.sub(r"1[3-9]\d{9}", "<手机号>", s)
p.write_text(s, encoding="utf-8")
print("DEVLOG 手机号已全部脱敏")

# README 里的示例 cookie 改成明显占位
p = ROOT_S / "README.md"
s = p.read_text(encoding="utf-8")
s = s.replace("cookie = _uid=12345678; UID=12345678; fid=1234; _d=1750000000000; vc3=xxxx...",
              "cookie = _uid=<uid>; UID=<uid>; fid=<fid>; _d=<时间戳>; vc3=<令牌>")
p.write_text(s, encoding="utf-8")
print("README 示例 cookie 已占位化")
