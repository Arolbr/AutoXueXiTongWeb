import pathlib

FE = pathlib.Path(r"R:\SuperStarWebService\frontend")

# ---------------- 1) QuoteBar：全页共用一个随机索引 ----------------
p = FE / "src" / "components" / "QuoteBar.vue"
s = p.read_text(encoding="utf-8")
if "__quoteIdx" not in s:
    s = s.replace("""onMounted(() => {
  idx.value = Math.floor(Math.random() * QUOTES.length);
});""",
"""onMounted(() => {
  // 同一页面里的多个实例共用一句；刷新页面才换
  const w = window as any;
  if (typeof w.__quoteIdx !== "number") {
    w.__quoteIdx = Math.floor(Math.random() * QUOTES.length);
  }
  idx.value = w.__quoteIdx;
});""", 1)

    # 手机端隐藏紧凑版（放导航里太高）
    if "@media (max-width: 720px)" in s:
        s = s.replace("@media (max-width: 720px) {",
"""@media (max-width: 720px) {
  .quote.compact { display: none; }""", 1)
    p.write_text(s, encoding="utf-8")
    print("QuoteBar 共用索引 + 手机隐藏紧凑版")

# ---------------- 2) App.vue：手机端单独一条细窄字幕 ----------------
p = FE / "src" / "App.vue"
s = p.read_text(encoding="utf-8")

if "mobileQuote" not in s:
    # 用户端：header 之后加一条（仅手机显示）
    s = s.replace("    </header>\n\n    <main>",
                  '    </header>\n\n    <QuoteBar class="mobileQuote" />\n\n    <main>', 1)
    # 管理端同理
    s = s.replace("    </header>\n    <main class=\"wide\">",
                  '    </header>\n    <QuoteBar class="mobileQuote" />\n    <main class="wide">', 1)

    s = s.replace(".logoBlock {",
""".mobileQuote { display: none; }
@media (max-width: 720px) {
  .mobileQuote { display: block; }
  .mobileQuote :deep(.quote) { padding: 4px 8px 0; }
  .mobileQuote :deep(.mask) { padding: 4px 8px; border-radius: 6px; }
  .mobileQuote :deep(.text) { font-size: 11px; letter-spacing: .6px; }
  .mobileQuote :deep(.copy) { padding-right: 70px; }
}
.logoBlock {""", 1)
    p.write_text(s, encoding="utf-8")
    print("App.vue 加手机端细窄字幕")
