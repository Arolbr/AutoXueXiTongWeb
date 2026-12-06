import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")

# 1) loadEvents 失败不再静默
s = s.replace('''  if (rebuilt.length) logs.value = rebuilt.slice(-500);
  const maxSeq = (evts as any[]).reduce((m, e) => Math.max(m, Number(e.seq || 0)), 0);
  if (maxSeq > lastSeq) lastSeq = maxSeq;
  } catch { /* 忽略 */ }
}''',
'''  if (rebuilt.length) logs.value = rebuilt.slice(-500);
  const maxSeq = (evts as any[]).reduce((m, e) => Math.max(m, Number(e.seq || 0)), 0);
  if (maxSeq > lastSeq) lastSeq = maxSeq;
  } catch (e: any) {
    notice.value = "读取日志失败: " + (e?.message || e);
    console.warn("[events] 读取失败", e);
  }
}''', 1)

# 2) 空日志给提示
s = s.replace('<pre class="log"', '<pre class="log"', 1)

p.write_text(s, encoding="utf-8")
print("loadEvents 失败可见")

# 3) 日志区加空态提示
p2 = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p2.read_text(encoding="utf-8")
if "暂无日志" not in s:
    import re
    m = re.search(r'<pre class="log"[^>]*>(.*?)</pre>', s, flags=re.S)
    if m:
        inner = m.group(1)
        s = s[: m.start()] + (f'<pre class="log">{inner if "{{" in inner else "{{ logs.join(\'\\n\') }}"}</pre>\n'
                              '    <p v-if="!logs.length" class="hint">暂无日志：任务可能还在排队，或正在启动浏览器…</p>') + s[m.end():]
        p2.write_text(s, encoding="utf-8")
        print("加空态提示")
    else:
        print("未找到日志块")
