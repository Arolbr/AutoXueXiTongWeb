import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")

# 1) open() 里补一次状态同步（否则 status 为空 → 显示"未知"）
s = s.replace("  try {\n    await loadEvents();", "  try {\n    await syncStatus();\n    await loadEvents();", 1)

# 2) statusInfo 空值兜底
s = re.sub(r"(const statusInfo = computed\([^)]*=>[^{]*\{)", r"\1\n  if (!status.value) return { text: \"加载中…\", cls: \"st-pending\" };", s, count=1)

# 3) 状态徽章后加 WS 圆点
if 'class="wsdot"' not in s:
    s = s.replace('''    <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>''',
'''    <span class="wsdot" :class="wsState"
          :title="wsState === 'open' ? '实时连接正常' : wsState === 'connecting' ? '正在连接…'
                 : wsState === 'denied' ? '连接被拒绝' : '连接断开'"></span>
    <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>''', 1)

p.write_text(s, encoding="utf-8")
print("状态兜底 + WS 圆点已加")
