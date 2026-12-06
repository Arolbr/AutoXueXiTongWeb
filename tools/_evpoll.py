import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\TaskDetail.vue")
s = p.read_text(encoding="utf-8")

# 把 open() 里那段"重建日志"抽成独立函数
start = s.index("  try {\n    const evts = props.admin ? await api.adminEvents(props.taskId) : await api.events(props.taskId);")
end = s.index("  } catch", start)
body = s[start:end]

# 提取内部的重建逻辑（去掉外层 try）
inner = body.split("\n", 2)[2]          # 跳过 try 行和 const evts 行
inner = inner.rstrip()

loader = '''async function loadEvents() {
  try {
    const evts = props.admin ? await api.adminEvents(props.taskId) : await api.events(props.taskId);
''' + inner + '''
  } catch { /* 忽略 */ }
}

'''

# 1) 删掉 open() 里的旧实现，换成调用 loadEvents()
s = s[:start] + "  try {\n    await loadEvents();\n" + s[end:]

# 2) 插入 loadEvents 定义（放在 pollQueue 之前）
s = s.replace("async function pollQueue() {", loader + "async function pollQueue() {", 1)

# 3) 轮询里也拉事件（这是关键：之前只在 open 拉一次）
s = s.replace("    } else if (me.status === \"RUNNING\") {\n      queueInfo.value = \"\";\n    }",
              "    } else if (me.status === \"RUNNING\") {\n      queueInfo.value = \"\";\n    }\n    await loadEvents();   // 每 3 秒同步一次日志/进度，进入即开始刷新", 1)

p.write_text(s, encoding="utf-8")
print("loadEvents 已抽出，轮询会持续刷新日志")
