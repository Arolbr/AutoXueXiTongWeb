import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\Admin.vue")
s = p.read_text(encoding="utf-8")

# 找到并替换手机端板块网格规则：改成一排四个小按钮
old = re.search(
    r"  /\* 手机端：板块四格等分整行[^/]*\*/\n(?:  .*\n)+?  table\.cards td\.mods\.grid::before \{ flex: 0 0 auto; \}",
    s)

new = """  /* 手机端：板块一排四个小按钮，等分、不换行、不错位 */
  table.cards td.mods.grid {
    display: flex;
    gap: 6px;
    width: 100%;
    flex-wrap: nowrap;
    justify-content: flex-start;
    align-items: center;
  }
  table.cards td.mods.grid .chip {
    flex: 1 1 0;
    min-width: 0;
    width: auto;
    padding: 6px 2px;
    font-size: 11px;
    line-height: 1.2;
    text-align: center;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  table.cards td.mods.grid::before {
    flex: 0 0 auto;
    margin-right: 2px;
  }"""

if old:
    s = s[: old.start()] + new + s[old.end():]
    p.write_text(s, encoding="utf-8")
    print("已替换手机端板块规则")
else:
    # 兜底：把 td.mods.grid 的 grid 规则整体改成 flex 版本
    s2 = re.sub(
        r"  table\.cards td\.mods\.grid \{[^}]*\}",
        new.split("\n", 1)[1].split("\n  table.cards", 1)[0],
        s, count=1)
    if s2 != s:
        p.write_text(s2, encoding="utf-8")
        print("已兜底替换 grid 规则")
    else:
        print("!! 未找到规则，需要人工检查")
