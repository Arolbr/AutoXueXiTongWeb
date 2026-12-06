import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")

# 1) 去掉重复的 onMounted（空的那个）
s = s.replace('onMounted(() => { /* 纯 WebSocket：不再轮询 */ });\n', "")

# 2) open() 加重入保护：避免连点/重复触发把刚建好的 WS 关掉
if "opening" not in s:
    s = s.replace("async function open() {", "let opening = false;\n\nasync function open() {\n  if (opening) return;\n  opening = true;", 1)
    # 在 open 末尾释放
    s = s.replace("  close = connectTask(", "  opening = false;\n  close = connectTask(", 1)

# 3) 详情页加「停止任务」按钮（运行中/等待中才显示）
if "停止任务" not in s:
    m = re.search(r'(\n\s*<span class="wsdot"[^\n]*\n[^\n]*\n)', s)
    btn = '''
    <button v-if="status === 'RUNNING' || status === 'PENDING'" class="stopBtn" @click="stopTask">停止任务</button>'''
    if m:
        s = s[: m.end()] + btn + s[m.end():]
    else:
        # 退化：插到状态徽章后
        s = s.replace('<span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>',
                      btn + '\n    <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>', 1)
    s = s.replace(".wsdot.closed { background: #ef5b6b; }",
'''.wsdot.closed { background: #ef5b6b; }
.stopBtn { margin-left: 12px; font-size: 12px; padding: 4px 12px; border-color: #7a2c2c; color: #ff9a9a; }
.stopBtn:hover { background: #3a1f1f; }''', 1)

p.write_text(s, encoding="utf-8")
print("去重复挂载 + 重入保护 + 停止按钮")
