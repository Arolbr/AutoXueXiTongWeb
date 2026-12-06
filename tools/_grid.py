import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\Admin.vue")
s = p.read_text(encoding="utf-8")

# 1) 板块单元格改成 2×2 网格，四行高度完全一致
s = s.replace('<td data-label="板块" class="mods">', '<td data-label="板块" class="mods grid">', 1)

if "mods.grid" not in s:
    s = s.replace(".mods { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }",
""".mods { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
/* 板块四个按钮排成 2×2，保证每一行高度、基线完全一样 */
.mods.grid { display: grid; grid-template-columns: repeat(2, 68px); gap: 6px; justify-content: start; }
.mods.grid .chip { width: 68px; padding: 4px 0; text-align: center; }""", 1)

# 2) 卡片模式下也保持 2×2 网格
s = s.replace("table.cards td.mods { justify-content: flex-end; flex-wrap: wrap; align-items: center; gap: 8px; }",
"""table.cards td.mods { justify-content: flex-end; flex-wrap: wrap; align-items: center; gap: 8px; }
  table.cards td.mods.grid { display: grid; grid-template-columns: repeat(2, 72px); grid-template-rows: repeat(2, auto); gap: 6px; justify-content: end; }""", 1)

p.write_text(s, encoding="utf-8")
print("板块改为 2×2 网格")
