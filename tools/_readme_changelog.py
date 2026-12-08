import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\README.md")
s = p.read_text(encoding="utf-8")

if "docs/CHANGELOG.md" not in s:
    s = s.replace("│   ├── PROTOCOL.md             桥接协议",
                  "│   ├── PROTOCOL.md             桥接协议\n│   ├── CHANGELOG.md            更新记录", 1)
    s = s.replace("## 常见问题",
                  "## 更新记录\n\n见 [docs/CHANGELOG.md](docs/CHANGELOG.md)。当前版本对应核心 `Kanade-2.11 version`。\n\n## 常见问题", 1)
    p.write_text(s, encoding="utf-8")
    print("README 已补更新记录入口")
else:
    print("README 已有入口")
