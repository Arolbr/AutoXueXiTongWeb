import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\App.vue")
s = p.read_text(encoding="utf-8")

# 1) 用 JS 判断是否手机（比纯 CSS 更可靠）
if "isMobile" not in s:
    s = s.replace("const detailId = ref<number | null>(null);",
"""const detailId = ref<number | null>(null);

// 手机端：字幕不放进导航栏（否则导航变厚），改为导航下方单独一条
const mq = window.matchMedia("(max-width: 720px)");
const isMobile = ref(mq.matches);
mq.addEventListener("change", (e) => { isMobile.value = e.matches; });""", 1)

# 2) 模板：按设备只渲染一个
s = s.replace("        <QuoteBar compact />\n      </div>", '        <QuoteBar v-if="!isMobile" compact />\n      </div>', 1)
s = s.replace("      <div class=\"logoBlock\">\n        <div class=\"logo\">SuperStar</div>\n        <QuoteBar compact />\n      </div>",
              '      <div class="logoBlock">\n        <div class="logo">SuperStar</div>\n        <QuoteBar v-if="!isMobile" compact />\n      </div>', 1)

s = s.replace('    <QuoteBar class="mobileQuote" />\n', '    <QuoteBar v-if="isMobile" class="mobileQuote" />\n')

# 3) 去掉依赖 CSS display 的那套（保留 :deep 尺寸微调）
s = s.replace(""".mobileQuote { display: none; }
@media (max-width: 720px) {
  .mobileQuote { display: block; }""", """.mobileQuote { display: block; }
@media (max-width: 720px) {""", 1)

p.write_text(s, encoding="utf-8")
print("App.vue: 按设备只渲染一个字幕实例")
