import pathlib

FE = pathlib.Path(r"R:\SuperStarWebService\frontend")

# ---------------- 1) App.vue 挂上 QuoteBar（用户端 + 管理端都显示） ----------------
p = FE / "src" / "App.vue"
s = p.read_text(encoding="utf-8")
if "QuoteBar" not in s:
    s = s.replace('import Wizard from "./views/Wizard.vue";',
                  'import Wizard from "./views/Wizard.vue";\nimport QuoteBar from "./components/QuoteBar.vue";', 1)
    # 用户端：header 之后
    s = s.replace("      </header>\n\n    <main>",
                  "      </header>\n\n    <QuoteBar />\n\n    <main>", 1)
    # 管理端：header 之后
    s = s.replace("    <main class=\"wide\"><Admin /></main>",
                  "    <QuoteBar />\n    <main class=\"wide\"><Admin /></main>", 1)
    p.write_text(s, encoding="utf-8")
    print("App.vue 挂载 QuoteBar")

# ---------------- 2) 手机端：板块 2×2 网格错位修复 ----------------
p = FE / "src" / "views" / "Admin.vue"
s = p.read_text(encoding="utf-8")

old_card = "  table.cards td.mods.grid { display: grid; grid-template-columns: repeat(2, 72px); grid-template-rows: repeat(2, auto); gap: 6px; justify-content: end; }"
new_card = """  /* 手机端：板块四格等分整行，不再固定 72px 导致溢出/错位 */
  table.cards td.mods.grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    grid-template-rows: repeat(2, auto);
    gap: 8px;
    width: 100%;
    justify-content: stretch;
  }
  table.cards td.mods.grid .chip {
    width: 100%;
    padding: 7px 0;
    font-size: 12px;
    white-space: nowrap;
  }
  table.cards td.mods.grid::before { flex: 0 0 auto; }"""

if old_card in s:
    s = s.replace(old_card, new_card, 1)
    p.write_text(s, encoding="utf-8")
    print("Admin.vue 手机端板块网格已修")
else:
    print("未找到旧规则，尝试追加")
    if "minmax(0, 1fr)" not in s:
        s = s.replace("@media (max-width: 900px) {", "@media (max-width: 900px) {\n" + new_card, 1)
        p.write_text(s, encoding="utf-8")
        print("已追加新规则")
