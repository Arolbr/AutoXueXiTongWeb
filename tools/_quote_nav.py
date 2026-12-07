import pathlib
import re

FE = pathlib.Path(r"R:\SuperStarWebService\frontend")

# ---------------- 1) QuoteBar 支持紧凑模式（放导航栏里） ----------------
p = FE / "src" / "components" / "QuoteBar.vue"
s = p.read_text(encoding="utf-8")
if "compact" not in s:
    s = s.replace("const idx = ref(0);", 'const props = defineProps<{ compact?: boolean }>();\n\nconst idx = ref(0);', 1)
    s = s.replace('<div class="quote">', '<div class="quote" :class="{ compact: props.compact }">', 1)
    s = s.replace(".quote { padding: 10px 18px 6px; }",
""".quote { padding: 10px 18px 6px; }
.quote.compact { padding: 0; max-width: 320px; }
.quote.compact .mask { padding: 4px 10px; border-radius: 8px; }
.quote.compact .text { font-size: 11.5px; letter-spacing: 1px; }
.quote.compact .copy { padding-right: 90px; }""", 1)
    p.write_text(s, encoding="utf-8")
    print("QuoteBar 紧凑模式")

# ---------------- 2) App.vue：挪进导航栏，logo 下面 ----------------
p = FE / "src" / "App.vue"
s = p.read_text(encoding="utf-8")

# 去掉原来独立放置的两处
s = s.replace("    </header>\n    <QuoteBar />\n", "    </header>\n", 1)
s = s.replace("      </header>\n\n    <QuoteBar />\n", "      </header>\n\n", 1)
s = s.replace('<QuoteBar />\n', '')

# 管理员 logo 下挂紧凑诗句
s = s.replace('      <div class="logo admin">SuperStar 管理后台</div>',
'''      <div class="logoBlock">
        <div class="logo admin">SuperStar 管理后台</div>
        <QuoteBar compact />
      </div>''', 1)

# 用户 logo 下挂紧凑诗句
s = s.replace('      <div class="logo">SuperStar</div>',
'''      <div class="logoBlock">
        <div class="logo">SuperStar</div>
        <QuoteBar compact />
      </div>''', 1)

# 样式：logo 竖排 + 诗句
if ".logoBlock" not in s:
    s = s.replace(".logo {", """.logoBlock { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.logo {""", 1)
p.write_text(s, encoding="utf-8")
print("App.vue 诗句移入导航栏")
