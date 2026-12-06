import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\ws.ts")
s = p.read_text(encoding="utf-8")

if "openedAt" not in s:
    # 记录连接存活时间：秒断不算成功，避免 retry 被重置导致无限闪
    s = s.replace("  let retry = 0;", "  let retry = 0;\n  let openedAt = 0;")
    s = s.replace('ws.onopen = () => { retry = 0; onState?.("open"); };',
                  'ws.onopen = () => { openedAt = Date.now(); onState?.("open"); };')
    s = s.replace('ws.onopen = () => { retry = 0; onState?.("open"); onOpen?.(); };',
                  'ws.onopen = () => { openedAt = Date.now(); onState?.("open"); onOpen?.(); };')

    # onclose：存活 <5 秒 视为失败（不重置 retry），稳定连接才重置
    s = s.replace('''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("off");''',
'''    ws.onclose = (e) => {
      if (closed) return;
      const lived = openedAt ? Date.now() - openedAt : 0;
      if (lived >= 5000) retry = 0;      // 稳定过一段时间才算成功
      onState?.("off");''', 1)
    s = s.replace('''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("closed");''',
'''    ws.onclose = (e) => {
      if (closed) return;
      const lived2 = openedAt ? Date.now() - openedAt : 0;
      if (lived2 >= 5000) retry = 0;
      onState?.("closed");''', 1)
    p.write_text(s, encoding="utf-8")
    print("ws.ts: 秒断不重置重试计数")

# 详情页：denied 时显示明确文字
p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")
if "实时连接已断开" not in s:
    s = s.replace('<span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>',
'''<span v-if="wsState === 'denied' || wsState === 'closed'" class="warnTag">实时连接已断开，点此重连</span>
    <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>''', 1)
    s = s.replace('.wsdot.closed { background: #ef5b6b; }',
'''.wsdot.closed { background: #ef5b6b; }
.warnTag { margin-left: 10px; font-size: 12px; color: #ff9a9a; cursor: pointer; }''', 1)
    p.write_text(s, encoding="utf-8")
    print("详情页断开提示")
