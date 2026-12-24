# Java ↔ Python 协议（JSONL）

Python 进程由 Java 启动，**stdin 收命令、stdout 发事件**，一行一条 JSON。
这样不需要开端口，进程死了 Java 立刻能感知。

## 1. 启动

```bat
set SUPERSTAR_HOME=R:\SuperStar
R:\python\python.exe -X utf8 R:\SuperStarWebService\python-bridge\bridge.py
```

## 2. 命令（Java → Python，stdin）

| cmd | 字段 | 说明 |
|---|---|---|
| start | `config`: ini 文本，`taskId`, `executionId` | 跑一轮；带 executionId 时先发 `task_started` 等 Java `start_ack`；兼容旧式无 executionId 直接运行 |
| start_ack | `executionId`, `ok` | Java 对 `task_started` 的确认；ok=true 才允许进入 Runner 正式执行，ok=false/超时退出且任务失败（额度预占会被释放） |
| stop | — | 进程退出（Java 随后 taskkill /T /F 兜底） |

## 3. 事件（Python → Java，stdout）

| type | 字段 | 说明 |
|---|---|---|
| hello | version, protocolVersion | 启动握手，当前 protocolVersion=2 |
| task_started | taskId, executionId, protocolVersion | Python 初始化完成、真正开始执行前发送；等待同 executionId 的 `start_ack`（默认超时 30s，环境变量 `SUPERSTAR_START_ACK_TIMEOUT`） |
| lane | lane, title, ratio, done, fail, pending, detail | 250ms 采样，仅在变化时发 |
| log | level, code, msg | 日志；`code` 是错误码（E1003 风控等） |
| task | status(finished/failed), report / code, error | 一轮结束 |

## 4. 风控与 IP 池联动

Python 抛 `CaptchaBlocked` 时日志带 `code=E1003`；
Java 读到含 `E1003` 的行就把当前 IP 记 strike、置 COOLING。

## 5. 生命周期

```
Java: lease IP → 生成 ini（注入 proxy = ...）→ 启动进程 → 发 start{taskId,executionId}
Python: hello → task_started → 等 start_ack{ok:true} → lane/log 事件流 → task 事件 → 退出
Java: 收到匹配 task_started → 事务确认额度预占→正式消费 + 启动次数 → 回 start_ack ok=true；确认前退出/失败/取消则释放预占
Java: 回收进程树（taskkill /T /F）→ release IP（captcha? cooling : idle）
```
