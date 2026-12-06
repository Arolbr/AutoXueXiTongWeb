import pathlib
import re

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\ws.ts")
s = p.read_text(encoding="utf-8")

# 给 connectTask / connectUser 加重连上限，避免无限刷 /api/ws/ticket
if "MAX_RETRY" not in s:
    s = s.replace("export type WsState", "const MAX_RETRY = 5;   // 最多重连 5 次，之后停下等用户手动重试\n\nexport type WsState", 1)

    # 三轮重连失败就停
    s = s.replace('''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("off");''',
'''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("off");
      if (retry >= MAX_RETRY) { closed = true; onState?.("denied"); return; }''', 1)

    # 退避：1,2,4,8,10 秒
    s = s.replace("retry = Math.min(retry + 1, 6);", "retry += 1;", 1)
    s = s.replace("timer = window.setTimeout(open, 1000 * retry);",
                  "timer = window.setTimeout(open, Math.min(1000 * Math.pow(2, retry - 1), 10000));", 1)
    p.write_text(s, encoding="utf-8")
    print("ws.ts 加重连上限与退避")

# connectTask 的 onclose 也加
s = p.read_text(encoding="utf-8")
if "MAX_RETRY" in s and s.count("MAX_RETRY") < 3:
    s = s.replace('''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("closed");''',
'''    ws.onclose = (e) => {
      if (closed) return;
      onState?.("closed");
      if (retry >= MAX_RETRY) { closed = true; onState?.("denied"); return; }''', 1)
    p.write_text(s, encoding="utf-8")
    print("connectTask 重连上限")
