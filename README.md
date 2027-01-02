# SuperStar WebService

把「学习通自动刷课」做成一个 **网页端、多用户、可管理** 的服务：用户在自己浏览器里选课、选板块、看实时进度；管理员统一管理账号、配额、封禁和任务队列。

> 原独立核心仓库 [Arolbr/AutoXueXiTong](https://github.com/Arolbr/AutoXueXiTong) 已停止维护并归档。**当前项目已整合全部核心代码，后续功能开发、问题修复及版本发布均以本仓库为唯一维护入口。**

本项目旨在提供课程学习过程管理与自动化辅助功能。使用者应自行遵守所在学校、平台服务条款及相关法律法规。

---

## 目录

- [它能做什么](#它能做什么)
- [整体架构](#整体架构)
- [先决条件](#先决条件)
- [快速开始](#快速开始)
- [管理员怎么设置](#管理员怎么设置)
- [用户怎么用](#用户怎么用)
- [AI 答题配置](#ai-答题配置)
- [高级设置](#高级设置)
- [管理后台](#管理后台)
- [目录结构](#目录结构)
- [常见问题](#常见问题)
- [安全说明](#安全说明)
- [更新记录](#更新记录)
- [托管赞助](#托管赞助)
- [License](#license)

---

## 它能做什么

| 板块 | 说明 |
|---|---|
| **视频** | 接口上报 / 真实浏览器播放（学习通要求真播时会自动回落浏览器），自动倍速、断点续播 |
| **文档 / 音频 / 图书** | 打开课件并停留足够时长，自动滚动/翻页；音频、图书任务点也走文档泳道 |
| **章节测验** | 抓题 → AI 作答 → 多轮复查投票 → 自动提交（可关闭自动提交） |
| **作业** | 抓题 → AI 作答 → 复查 → 保存草稿/提交；支持截止时间过滤 |
| **人工核验** | 需要扫码或人工核验时停下等待，网页弹提示/二维码；**人脸自动核验已暂停**，需要人脸核验的课程请自行处理 |
| **验证码** | 先自动识别，识别不出再弹窗让你手输 |

其他能力：

- 多用户隔离：每个人的学习通账号、Cookie、AI Key、任务完全独立
- 多设备 token 隔离：同一设备复用 token，换设备后旧会话失效（前端只提示，不自动登出，需手动退出重登）
- 管理员：配额、封禁（账号级 + 板块级）、任务队列排序、全局并发上限、实时查看任意任务
- 实时进度：四栏（视频 / 文档 / 章节测验 / 作业）+ 分板块日志，走 WebSocket 推送
- 分板块日志：**系统 / 视频 / 文档 / 章节测验 / 作业** 五个标签分开显示，支持等级配色（DEBUG 白、INFO 蓝、WARN 黄、ERROR 橙、FATAL 红）
- 登录方式：普通用户支持账号密码、手机验证码、扫码登录（均为学习通官方接口）；管理员仅账号密码登录

---

## 整体架构

```
浏览器 (Vue3 + TS + Vite)
        │  HTTP / WebSocket
        ▼
Spring Boot 3 (Java 21)  ── MyBatis-Plus ── MySQL 8
        │  每个任务拉起一个独立子进程，stdin/stdout 走 JSONL
        ▼
SuperStar Python 核心（浏览器自动化 + 协议实现）
        │  CDP
        ▼
Chrome（每任务独立 profile，任务结束自动回收）
```

- **Java 侧**：账号、配置、任务、队列、权限、日志
- **Python 侧**：真正干活（登录、解析章节、播视频、做题），通过 `python-bridge/bridge.py` 与 Java 通讯
- **数据库**：所有配置都存在 MySQL 里，按账号唯一（`acc:<学习通账号>`），**不是**每个用户一个 config.ini；AI API Key 与学习通 Cookie 都以 AES-256-GCM 密文保存，加密主密钥默认保存到数据库 `sys_secret`（可用 `superstar.secret-key` 外部覆盖），旧明文 Cookie 会在启动时自动迁移加密；清理 `data` 目录不会丢失已保存的配置
- **调度部署**：单线程调度器 + 有界任务执行池（等待任务只存在数据库队列里，不为每个排队任务创建轮询线程）；并发槽与进程归属目前保存在单个 JVM 内，**只支持单实例部署**；不要把同一个数据库同时接到多个 Spring Boot 实例。多实例调度需要后续引入数据库 / Redis 任务租约与 executionId/fencing token。

---

## 先决条件

### 直接用发布包（推荐普通用户）

发布包已包含后端、前端静态资源和 Python 核心，不需要安装 Maven / Node.js。需要：

| 软件 | 说明 |
|---|---|
| Java | 21（推荐 21 LTS） |
| Python | 3.11+（推荐 3.13），并安装 `python-core/requirements.txt` 依赖 |
| MySQL | 8.0，唯一数据库，**不支持 SQLite / H2** |
| Chrome / Chromium / Edge | 用于需要真实浏览器播放 / 文档阅读的课程 |

Windows 便携包启动脚本会自动检查环境并尝试用 `winget` 安装缺失的 Java 21 / Python / MySQL；Linux 请自行安装（如 Debian/Ubuntu：`openjdk-21-jre mysql-server python3 chromium fonts-noto-cjk`）。

### 从源码构建 / 开发

除上述运行依赖外，还需要：

| 软件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | 必须 21+ |
| Maven | 3.9+ | 或用 IDEA 自带的 |
| Node.js | 20+ | 前端构建 |
| MySQL | 8.0 | 唯一数据库 |
| Python | 3.11+ | 推荐 3.13 |
| Chrome | 最新版 | 浏览器自动化与真实播放 |

本仓库已经包含完整的 Web 服务层及 Python 核心执行模块（`python-core/`），无需另外下载独立核心仓库。

---

## 快速开始

有三种方式，**普通部署优先看「方式一」**；想自己构建便携包看「方式二」；改代码或调前端看「方式三」。

### 方式一：直接使用发布包（最简单）

1. 从 [GitHub Releases](https://github.com/Arolbr/AutoXueXiTongWeb/releases) 下载发布文件：
   - 完整包：`SuperStarWeb-portable.zip`（约 36 MB）；或
   - 分卷包：把 `dist/release` 下的 `SuperStarWeb-portable.zip.001`、`.002`、`join-and-extract.*`、`SHA256SUMS.txt` 全部下载到同一目录，然后运行 `join-and-extract.bat`（Windows）或 `bash join-and-extract.sh`（Linux/macOS）合并解压。
2. 解压得到 `SuperStarWeb` 目录。
3. 启动：
   - **Windows**：双击目录里的 `启动服务.bat`；
   - **Linux / macOS**：`chmod +x start.sh && ./start.sh`。
4. 启动脚本会自动检查 Java / Python / 依赖 / MySQL / Chrome，按需建表并挑选一个空闲端口（从 **7080** 起，避开 Hyper-V 保留段），最后打印访问地址。首次运行可能要求输入 MySQL root 密码（仅用于检查和建库），也可以提前设置环境变量 `MYSQL_PWD`。
5. 首次使用前建议设置管理员环境变量：

   ```bat
   :: cmd
   set SUPERSTAR_ADMIN=你的学习通手机号
   ```

   ```powershell
   # PowerShell
   $env:SUPERSTAR_ADMIN = "你的学习通手机号"
   ```

   管理员账号配置详见下文「管理员怎么设置」。

> 可选：便携包启动脚本检测到已安装并配置好 authtoken 的 ngrok 时，会自动尝试提供公网访问地址；没有安装不影响本机/局域网使用。

### 方式二：Windows 一键构建便携包

在仓库根目录操作：

1. **准备 MySQL**：双击根目录的 `init-mysql.bat`，按提示输入 MySQL root 密码。脚本会创建 `superstar` 库、`superstar / superstar` 账号并导入表结构。
   - 如果 `mysql.exe` 不在 PATH 中，先编辑 `init-mysql.bat` 顶部的 `MYSQL_BIN` 为完整路径。
   - 也可手动导入 `backend/src/main/resources/schema-mysql.sql`（`docs/schema.sql` 是纯表结构版本）。
2. **安装 Python 依赖**（在仓库根目录）：

   ```bat
   python -m pip install -r python-core\requirements.txt
   ```

   确保 `python` 在 PATH 中；如果本机有多个 Python，建议把 `SUPERSTAR_PYTHON` 指向实际解释器的完整路径。
3. **一键构建**：双击根目录的 `build-release.bat`（或执行 `powershell -ExecutionPolicy Bypass -File build-release.ps1`）。需要本机有 JDK 21、Maven、Node.js，并已执行过 `npm install` 或让脚本自动安装前端依赖。脚本会构建前端、嵌入后端静态资源并打包，生成：
   - `dist/SuperStarWeb/`：可直接运行的展开目录；
   - `dist/SuperStarWeb-portable.zip`：完整便携包；
   - `dist/release/`：按 24MB 切好的 GitHub Release 分卷（每个文件小于 25MB）以及合并脚本、SHA256 校验文件。
4. 运行 `dist/SuperStarWeb/启动服务.bat`（或使用 GitHub Release 的分卷解压后运行）。

> 如果旧服务正在运行占用了 `dist/SuperStarWeb`，构建脚本会把新版本保留在 `dist/SuperStarWeb.new`，zip 和 release 分卷仍会更新；停掉旧服务后再切换到新目录即可。

### 方式三：源码开发运行

1. **准备数据库**：同方式二的第 1 步；`backend/src/main/resources/application.yml` 不再提供默认数据库账号/口令，启动前**必须**通过环境变量 `DB_USER` / `DB_PASSWORD` 提供连接凭据（数据库地址仍可用 `spring.datasource.url` 覆盖）：

   ```yaml
   jdbc:mysql://127.0.0.1:3306/superstar?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&characterEncoding=UTF-8
   # 必须设置环境变量 DB_USER / DB_PASSWORD（无默认账号口令）
   ```

2. **安装 Python 依赖**（仓库根目录）：

   ```bat
   python -m pip install -r python-core\requirements.txt
   ```

3. **打包并启动后端**（注意：下面的 `java -jar` 要从**仓库根目录**运行，这样默认的 `./python-core`、`./python-bridge/bridge.py` 相对路径才能解析到）：

   ```bat
   cd backend
   mvn -DskipTests package
   cd ..
   set SUPERSTAR_ADMIN=你的学习通手机号
java -jar backend\target\superstar-web-0.2.0.jar
   ```

   看到 `Started Application in x seconds` 即启动成功，默认端口 **8080**。
   - Windows 如果 `mvn` 不识别，用 `mvn.cmd`。
   - 如果想在 `backend` 目录直接 `mvn spring-boot:run`，需要先设置 `SUPERSTAR_HOME=..\python-core` 和 `SUPERSTAR_BRIDGE=..\python-bridge\bridge.py`（否则相对路径会按 `backend` 解析而找不到核心）。
   - 如果 `python` 不是你要用的解释器，设置 `SUPERSTAR_PYTHON=C:\路径\python.exe`。

4. **启动前端开发服务器**（另开一个终端）：

   ```bat
   cd frontend
   npm install
   npm run dev
   ```

   打开 <http://127.0.0.1:5173>。Vite 已配置把 `/api`、`/ws` 代理到 `127.0.0.1:8080`，不需要额外配跨域。若后端不是 8080 端口，请相应修改 `frontend/vite.config.ts` 的 proxy 或直接用后端同端口访问内置的构建后前端（方式二）。

5. **登录**：
   - 普通用户：账号密码 / 验证码登录 / 扫码登录三种方式（均走学习通官方接口）；
   - 管理员：只保留账号密码登录。管理员账号必须提前配置（见下一节），不是“第一个登录的人自动成为管理员”。

---

## 管理员怎么设置

管理员账号只认手机号/账号精确匹配，且只有一个管理员。账号来源优先级：

1. 数据库 `sys_setting` 表的 `admin_account`（为空则忽略）；
2. `application.yml` 的 `superstar.admin-account`，默认 `${SUPERSTAR_ADMIN:}`。

推荐用环境变量在启动前指定：

```bat
set SUPERSTAR_ADMIN=你的学习通手机号
```

```powershell
$env:SUPERSTAR_ADMIN = "你的学习通手机号"
```

> 如果之前已经在数据库 `sys_setting` 里写过 `admin_account`，数据库值优先于环境变量；请确认两处不要冲突。两者都为空时，系统不会自动产生管理员，所有人都会是普通用户。

设置步骤：

1. 启动服务后打开登录页，切到 **「管理员登录」** 标签；
2. 用与管理员配置一致的账号密码登录 → 进入管理后台（只有管理功能，没有刷课界面）；
3. 如果想让同一个号也能刷课，点右上角 **「切换到刷课」**。

管理后台能做的：

| 功能 | 位置 |
|---|---|
| 全局并发上限（同时跑几个任务） | 顶部 |
| 用户列表：配额、封禁、板块级封禁、查看 AI 配置是否已配置（脱敏） | 用户管理 |
| 任务队列排序（↑↓ 上移下移 / 改优先级） | 任务队列 |
| 全部任务：中文状态、停止、删除、批量清理、**详情**（实时四栏 + 分板块日志） | 全部任务 |
| 实时连接状态（WS 连通指示） | 顶部状态条 |
| 手动清理僵尸 Chrome | 管理操作 / 接口 `/api/admin/chrome/sweep` |

**封禁规则**：

- 被封的账号**连登录都会被拒**，已登录的会话也会立刻 403
- 板块级封禁：禁掉「章节测验」后，用户勾了也建不了任务
- 管理员账号不可被封禁（防止把自己锁在外面）

---

## 用户怎么用

1. **登录** → 进「开始刷课」
2. **选课程**：支持搜索、分页、全选本页
3. **选板块**：视频 / 文档 / 章节测验 / 作业，至少选一个
4. 若勾了章测或作业，请先在「**高级 → AI 答题配置**」里填写并校验 **API Key**（已配置过可直接使用，也可随时回来修改模型或 Key）
5. 点「开始执行」→ 自动跳到任务详情

任务详情里能看到：

- 四栏进度条（视频会实时走，显示 `已看/总时长`、倍速；卡片和日志区使用固定高度，避免日志/标题变化时页面来回跳动）
- 卡密与额度相关列表（批次、卡密、额度授权、流水、启动记录、兑换记录）均分页展示（每页 8 条）
- 课程列表按学习通 `courseId` 去重：同一门课返回多个教学班（相同 `courseId`、不同 `clazzId`）时只保留较新的班级，用户端与管理员端不再出现两门一模一样的课程；不同 `courseId` 的同名课程不会被误合并
- 实时日志：按 **系统 / 视频 / 文档 / 章节测验 / 作业** 五个板块分开显示，并支持等级配色（DEBUG 白、INFO 蓝、WARN 黄、ERROR 橙、FATAL 红）；默认日志级别为 INFO，只有在配置里主动设 `log_level = DEBUG` 时才输出调试信息
- 需要人脸时按提示人工处理（**人脸自动核验已暂停**，需要人脸核验的课程请自行处理）；需要验证码时弹缩略图让你输入
- 「停止任务」按钮
- 顶部「← 返回列表」按钮，可回到我的任务列表

「我的任务」列表里可以：看状态（运行中/完成/中断/失败/等待中）、查看排队位次、删除记录、批量清理已结束记录。

> 普通用户登录页的账号密码 / 验证码 / 扫码三种登录方式都走学习通官方接口；**管理员登录仍然只保留账号密码方式**。

---

## AI 答题配置

章节测验和作业需要 AI。接口地址固定为 DeepSeek，在「**高级 → AI 答题配置**」里填写、校验和修改自己的 Key（向导不再弹窗；支持只切换模型、保留原 Key）：

| 模型 | 说明 |
|---|---|
| `deepseek-chat` | 快、便宜，适合大多数章节测验/作业 |
| `deepseek-reasoner` | 推理更强、慢一些，复杂题目更稳 |

要点：

- **每个人的 Key 存自己的配置里**（数据库 `app_config`，按 `acc:<账号>` 隔离），互相看不到；
- Key 以 AES-256-GCM 密文落库（`enc:v1:...`），加密主密钥默认保存在数据库 `sys_secret`（可用 `superstar.secret-key` 环境变量/配置覆盖）；
- 因此清理 `data` 目录（cookies、Chrome profile、旧 `secret.key`、日志等）不会让已保存的 Key 失效；只有早期用已丢失的旧 `data/secret.key` 加密的密文无法恢复，需要重填一次；
- 只有跑任务时才解密回填，管理员在用户列表里只能看到脱敏结果（如 `sk-abc…1234`）。

---

## 卡密与额度系统

管理员后台新增「**卡密与额度管理**」独立标签页，数据库升级脚本为 `docs/migration-quota.sql`（可重复执行、不删旧数据；应用启动也会自动幂等补表）。详细说明见 [docs/quota-card-system.md](docs/quota-card-system.md)、[docs/API-quota.md](docs/API-quota.md)。

- **旧字段含义不变**：`app_user.quota` 仍是「同时活跃任务数上限（并发槽）」，不是课程额度。
- **三种卡密**：
  - `GENERAL` 通用课程额度：每选 1 门课消耗 1 门，不限课程和板块；
  - `COURSE` 指定课程额度：绑定后端课程 stable key（不是课程名称）；
  - `SECTION` 指定板块额度：绑定 `video` / `document` / `quiz` / `homework`。
- **额度优先级（方案 B 原子回退）**：SECTION → COURSE → GENERAL。系统先用纯计算生成整案计划；任一板块或课程额度不足，整个方案作废回退下一级，绝不允许“扣了一半再换类型补”。通用额度也不足则直接拒绝启动。
- **卡密系统独立开关（额度校验总开关）**：默认关闭，管理员在「卡密与额度管理」顶部启用，状态持久化数据库，所有签发/兑换 API 后端强制校验并写审计日志。关闭时：不能创建批次/签发/兑换，历史记录仍可查看；**所有用户启动任务都暂停校验和扣除课程额度**（包括已有额度授权的用户），已发放额度余额原样保留，重新开启后继续按规则校验和消费；重新开启后无额度用户会被提示额度不足（需兑换或管理员发放）。
- **任务使用限制**：每个用户可设 `task_window_hours`（默认 24）、`task_max_launches`（默认 0=不限）、`task_max_courses`（默认 0=不限）；采用真正滑动窗口按 `confirmed_at >= now - N 小时` 统计；后端在普通建任务、管理员代开、自动重试等入口统一校验并去重课程 ID，直接调 API 也不能绕过。
- **启动确认闭环**：提交任务只做校验和预占（额度 + 启动名额），排队不扣次数；调度器拉起 Python 后发送 `taskId + executionId`，Python Core 真正准备执行前发 `task_started`，Java 在事务里把预占转正式消费/确认启动并回 `start_ack ok=true` 后 Python 才进入 Runner。确认前失败/超时/取消释放预占且不产生消费流水；确认后失败/取消保留真实扣费，不自动退款。重复 `task_started` 幂等不重复扣费；服务启动及定时任务会回收过期/孤儿预占（默认 24 小时 TTL）。
- **充值/发卡**：管理员批量签发 1~5000 张前**必须选择绑定对象**：某个具体用户，或「**全部用户**」（任何登录用户都可以兑换，但每张仍然只能兑换一次，先到先得，兑换后立即变为已兑换/已失效，其他人再兑换失败；指定课程额度必须选具体用户，因为它要读取该用户课程列表）。额度类型细分为：**通用额度**、**指定课程额度**（先选用户后该选项才可用；课程只能从下拉列表选择，数据来源是后端读取所选用户的学习通课程列表，后端创建时再校验课程归属并强制使用课程真实名称，读取失败/为空则禁止签发且不提供手填兜底；单张额度固定为 1 门，不能填写能刷几门课，需要多次请生成多张）和**板块额度**（进一步细分视频额度 / 文档额度 / 章节测验额度 / 作业额度，可填多门）。具体用户卡密只允许绑定用户本人兑换，其他用户即使拿到卡密也会被后端 403 拒绝且卡密不被消耗；旧版未绑定卡密不再允许兑换。原始卡密只在生成响应显示一次，可下载 TXT/CSV；数据库只存 SHA-256 摘要与脱敏掩码；可查询批次/卡密状态、禁用未兑换卡密、作废批次未兑换部分；已兑换卡密不能禁用/删除。
- **管理员调账**：可查看用户通用/指定课程/指定板块额度、已消耗/预占/可用、兑换记录、流水与启动记录；手动增加/扣减/退款都必须填写原因并记录管理员与独立流水，退款不删除原消费记录。
- **用户端**：导航栏独立「**卡密兑换**」标签页（在「高级」旁边）：查看自己的额度明细、最近窗口启动次数/剩余启动次数/单次最多课程数；卡密系统开启时显示兑换框；兑换成功展示类型/数量/适用范围；「我的卡密兑换列表」展示卡密ID、卡密额度、类型、适用范围、兑换时间与脱敏卡密，并可查看自己的流水。
- **有效期与删除**：卡密有效期截止时间必须晚于发卡时间；用户删除任务记录后仅用户端隐藏，管理员端仍能看到，管理员也删除后才彻底清除（管理员单独删除同理）；卡密管理历史批次/卡密列表支持单条删除及一键删除：未兑换卡密/无兑换批次物理删除，含已兑换记录的批次或已兑换卡密从管理员列表软删除隐藏（数据库账目、额度来源、流水、用户兑换记录保留）；已消耗或预占额度、已确认启动记录仍受账务保护不可物理清除。

## 高级设置

「高级」页把常用 config.ini 可调项做成了开关/下拉，不用手写配置文件。当前包含：

| 分组 | 项目 |
|---|---|
| video | 视频引擎（auto/api/browser）、视频并发路数、播放倍速、后台运行浏览器、无进度超时 |
| task | 跳过已完成任务点、章节间隔最小值 |
| homework | 距截止小于 N 小时跳过、最低得分率（低于则重做） |
| quiz | 章节测验自动提交 |
| ai | 答案采纳阈值、AI 复查轮数、单题最多复查轮数 |
| runtime | 单课时间上限、非视频泳道可切前台 |
| network | 请求超时、请求重试次数、代理地址 |
| ui | 背景图（yppp 随机图 / none 关闭） |

**人脸核验**：高级页的「人脸核验（自动通过）」区域已禁用，后台也不再给任务注入人脸视频/照片。配置项 `superstar.face-auto-enabled` 默认为 `false`；如以后需要恢复，请同时恢复前端入口并把该开关设为 `true`。

**风控**：触发验证码后如果反复不过，任务会停下并提示你休息一段时间。想降低触发概率，把「章节间隔」调大（8~20 秒）、接口模式并发设为 1。

---

## 目录结构

```
SuperStarWebService/
├── backend/                    Spring Boot 服务
│   └── src/main/
│       ├── java/com/superstar/web/
│       │   ├── config/         鉴权拦截器、WebSocket 配置、库结构迁移
│       │   ├── controller/     任务 / 认证 / 配置 / 课程 / 管理 / AI / 人脸
│       │   ├── entity/         表实体
│       │   ├── mapper/         MyBatis-Plus Mapper
│       │   ├── service/        任务调度、配置、课程、登录、票据、加密
│       │   └── ws/             任务流 / 登录流 / 管理流 WebSocket
│       ├── resources/
│       │   ├── application.yml
│       │   ├── schema-mysql.sql
│       │   └── static/         构建后的前端静态资源（已跟踪，构建脚本会更新）
│       └── test/               后端单元测试
├── frontend/                   Vue3 + TS + Vite
│   ├── src/
│   │   ├── views/              登录 / 向导 / 任务列表 / 详情 / 高级 / 管理
│   │   ├── components/         泳道卡片、站点页脚、代理面板、诗文栏等
│   │   ├── api.ts              所有接口
│   │   ├── ws.ts               WebSocket（一次性 ticket 鉴权）
│   │   └── status.ts           状态中文与配色
│   └── vite.config.ts          开发服务器与 /api、/ws 代理
├── python-bridge/bridge.py     Java ↔ Python 的 JSONL 桥
├── python-core/                已整合的 Python 核心执行模块（登录、播放、测验、作业等）
│   ├── superstar/              核心业务模块
│   ├── tools/                  自测 / 调试脚本
│   ├── tests/                  Python 单元测试
│   └── requirements.txt        Python 依赖
├── packaging/                  便携版启动脚本、分卷解压脚本与打包模板
├── build-release.bat           一键构建并生成便携包/Release 分卷（Windows）
├── build-release.ps1           一键构建打包脚本主逻辑
├── init-mysql.bat              根目录一键建库建表（Windows）
├── docs/
│   ├── PROTOCOL.md             桥接协议
│   ├── CHANGELOG.md            更新记录
│   └── schema.sql              只含表结构的建库脚本
├── dist/                       本地构建产物（已加入 .gitignore）
└── README.md
```

---

## 常见问题

**Q：`mvn spring-boot:run` 或 `java -jar` 启动后，任务报找不到 `python-bridge/bridge.py` / `python-core`？**
A：`application.yml` 里的 `./python-core`、`./python-bridge/bridge.py` 是相对**启动时工作目录**解析的。要么从仓库根目录运行打包后的 jar（`java -jar backend\target\superstar-web-0.2.0.jar`），要么显式设置 `SUPERSTAR_HOME` 和 `SUPERSTAR_BRIDGE` 为绝对路径（或在 `backend` 目录用 `..\python-core` / `..\python-bridge\bridge.py`）。

**Q：刷新课程是空的 / 502？**
A：先在仓库根目录运行 `python python-core\tools\selftest.py`（或 `cd python-core && python tools/selftest.py`）检查 Python 核心依赖和配置，再登录后查看任务详情日志或后端服务端日志定位桥接层错误（安全整改后公开的 `/api/courses/debug` 调试接口已下线）。

**Q：任务一直「等待中」？**
A：并发上限被占满了。管理员把全局「同时运行上限」调大，或在任务队列里把这条上移。

**Q：服务重启后排队中的任务会丢吗？**
A：不会。重启时 `PENDING` 任务保留排队并重新交给调度器；上次处于 `RUNNING` 的任务无法确认旧进程归属（单实例无租约/executionId），会保守标记为 `STOPPED`，需要手动重新开始。

**Q：任务详情日志太多 DEBUG？**
A：日志级别跟随配置 `[storage] log_level`，默认是 `INFO`，正常业务日志以 INFO / WARN / ERROR 为主。只有在配置里把 `log_level` 改成 `DEBUG` 才会输出白色调试日志；前端仍支持 DEBUG 的白色样式。

**Q：视频卡在 0% / 加载中？**
A：多半是这节的页面结构（第一页是 pptx，视频要点卡片才出现）或需要人工核验。程序会先尝试点视频卡片，再判断风控页；需要人脸核验时请自行在学习通 APP 完成。

**Q：后台一堆 Chrome 进程？**
A：一个 Chrome 实例本身就是十几个进程（渲染器 + GPU + 网络服务）。本版本已做治理：每任务独立受管 profile、启动与定时只清扫不属于存活任务进程树的受管 Chrome、任务结束按 profile 精确回收并删除目录、7 天前的目录自动清除；不再使用全局 `pkill -f chrome-profile` 模糊杀进程。

**Q：清理 `data` 目录后 AI Key 会丢吗？**
A：不会。AI Key 加密保存在数据库 `app_config`，加密主密钥默认保存到数据库 `sys_secret`；只有早期用已经丢失的旧 `data/secret.key` 加密的密文无法解密，需要重新填一次。

**Q：人脸自动核验还能用吗？**
A：已暂停。用户高级页的人脸核验区域已禁用，后台任务不再注入人脸视频/照片；需要人脸核验的课程请自行处理。`superstar.face-auto-enabled` 默认 `false`。

**Q：能不能不用 MySQL？**
A：不能。本项目只支持 MySQL 8。

---

## 安全说明

### 0.1.5 生产部署与安全配置

- **外部主密钥（必须）**：生产启动设置 `SPRING_PROFILES_ACTIVE=prod`（或 `SUPERSTAR_ENV=production` / `SUPERSTAR_REQUIRE_EXTERNAL_SECRET=true`），通过 `SUPERSTAR_SECRET_KEY` 提供 Base64 编码的 32 字节主密钥（`openssl rand -base64 32` 生成并妥善保存，不提交 Git/日志）。缺失时生产启动直接失败，不再把主密钥写入业务库 `sys_secret`；开发环境未设置生产标记时保留原 sys_secret 方便初始化。密钥轮换可把旧密钥放 `SUPERSTAR_SECRET_KEY_PREVIOUS`（逗号分隔），系统会解密旧密文并在重新保存时用新密钥加密；验证旧数据可解密前不要删除旧密钥。升级前备份数据库与密钥。
- **数据库账号**：所有环境启动都必须由环境变量提供 `DB_USER` / `DB_PASSWORD`，`application.yml` 已移除默认 `superstar/superstar`（`application-prod.yml` 同样无默认）；请使用独立强密码账号并定期轮换，MySQL 建议仅监听 `127.0.0.1` 或内网，不要公网开放 3306。
- **Token 存储**：数据库 `app_user.token / admin_token` 只保存 SHA-256 摘要；启动自动把旧明文 Token 原地转摘要，旧客户端无需重新登录。每次新登录生成新的 256 bit Token 并使旧摘要失效；管理员 Token 仅允许 `/api/admin/**` 与 `/api/ws/ticket`，用户 Token 不能访问管理端接口。不要把 Token 写入日志/URL。
- **前端 Token / XSS**：保留 localStorage 兼容现有登录/ngrok；未使用 v-html/innerHTML/eval，长 Token 不进 URL（WebSocket 一次性 ticket），并已加 CSP 与基础安全响应头。未来若迁移 HttpOnly Cookie 需同步设计 CSRF 与 WS ticket。
- **错误信息**：默认仅返回安全中文提示，5xx 不回显内部异常，完整堆栈只写服务端日志。
- **版本/健康**：`/api/version` 现在需要登录 Token 才能访问，且只返回 `version/webVersion`（不再暴露组件名/Python 核心系列）；Admin「系统健康监控」首次通过 HTTP 拉取，之后由管理端 WebSocket 每约 3 秒实时推送（`{"type":"health","data":...}`），展示真实 JVM/磁盘/DB/Redis PING/任务/进程/WebSocket 各通道连接数/在线用户数（在线用户按 user+task 通道去重；WebSocket 与 Redis 均为实时采集）。
- **自动化测试/发布**：`.github/workflows/ci.yml` 含 Java/Python/Vue/打包；`build-release.ps1` 不再跳过 Maven 测试。Python `tools/selftest.py` 依赖真实 config.ini/学习通 Cookie，CI 只运行 unittest 与语法检查并说明原因。
- **迁移**：继续幂等启动迁移（`SchemaMigrator` + `QuotaService` + `TokenHashService`），暂未自动启用 Flyway；后续按“旧库基线识别 → V1 基线 → 逐版本迁移”实施，不重建现有库。

### 2027-01-02 第二轮安全评估整改（v0.2.0）

- **id=18 `/api/courses` 资源耗尽（High）**：`CourseService` 增加每用户 6 次/分钟频率限制、同一用户单任务锁、全局课程查询并发信号量（默认 2，`superstar.courses-max-concurrent`），超限快速返回 429；`CourseController` 接口保持不变。
- **id=19/id=15 XFF 限流绕过（Medium）**：`ClientIpResolver` 默认不再信任任何转发头（`superstar.trusted-proxies` 默认为空）；仅当直连来源是显式配置的受控代理时，从右向左取第一个非代理 IP，客户端伪造最左侧 XFF 无效；后端默认监听 `127.0.0.1`（`server.address` / `SERVER_ADDRESS`），需要局域网访问时显式设置；本机 ngrok 部署通过环境变量显式设置 `SUPERSTAR_TRUSTED_PROXIES=127.0.0.1,::1,0:0:0:0:0:0:0:1`。
- **id=20 匿名 QR 会话占满登录池（Medium）**：`LoginService` 增加按登录方式的独立配额与 TTL：QR 全局最多 3 个、90 秒；短信全局最多 8 个、300 秒；密码登录 180 秒；会话清理器每 15 秒按 TTL 销毁超时会话，保证全局 20 个登录槽位始终为密码登录保留余量。
- **id=13 Vision Base URL SSRF 候选（Low）**：Java `ConfigService` 对所有主机名（含十进制/十六进制 IP、末尾点、nip.io 等）统一 DNS 解析并拒绝私网/回环/链路本地/CGNAT/保留/组播/元数据地址；Python `config.py` 移除 DNS 缓存并在 `vision.py` 每次请求前重新校验、`allow_redirects=False`，不跟随 3xx 跳转。
- **id=16 异常兜底 500（Low）**：`GlobalExceptionHandler` 对请求方法不支持 405、Content-Type 不支持 415、非法/畸形/深嵌套 JSON 与类型错误 400、上传过大 413 做明确映射，不再写 ERROR 堆栈。
- **id=14 `/api/config` 健壮性（Info）**：顶层键白名单校验（拒绝 `do_exam` 等未知键与非对象 body）；`PUT /api/config` 改为递归数组合并语义，未提交字段保持原值，不再整份覆盖清空配置；读取历史配置时自动忽略脏顶层字段。
- **id=17 Token 生命周期（Info）**：新增 `token_expires_at` / `admin_token_expires_at` 列与迁移，登录签发绝对过期时间（默认 24 小时，`superstar.token-ttl-hours`）；`AuthInterceptor` 拒绝过期/无到期时间的 Token（401「登录已过期」）；新增 `POST /api/auth/logout` 清除该账号普通/管理员 Token 与过期时间，前端「退出」先调用后端吊销再清本地登录态。
- **id=21 请求体健壮性（Info）**：新增 `JsonBodyLimitFilter` 限制 JSON 请求体最大 256KB（`superstar.max-json-body-bytes`，超限 413），`JacksonConfig` 限制嵌套深度 64、字符串 20 万、数字 100 位；深嵌套数组/对象由 advice 返回 400 而非 500。
- **id=7 依赖残余 CVE（Info）**：Spring Boot 保持当前仓库可选的最新 3.5.x（3.5.16，Dependabot 的 4.2.x 大版本 PR 与 MyBatis-Plus Boot3 starter 不兼容，已配置 Dependabot 忽略该大版本）；logback 覆盖升级到 1.5.38；MyBatis-Plus 3.5.19、Vite 8.4.6、plugin-vue 6.1.2、Vue/TS 锁定兼容版本；mysql-connector-j 当前可用 9.7.x 仅 9.7.0，待上游发布更高补丁后由 Dependabot 跟进。
- **CI 失败修复**：原 OWASP Dependency-Check job 因 NVD 无 API Key 返回 429 导致每次 CI 失败；CI 改用无密钥、稳定的官方 OSV-Scanner reusable workflow（`v2.8.1`，结果上传 Code Scanning，`fail-on-vuln: false` 仅报告不阻断），保留 `npm audit --audit-level=high` 作为阻断检查与 Maven OWASP 插件供本地使用；Dependabot 忽略不兼容的大版本自动 PR。
- **版本统一**：`backend/pom.xml`、`application.yml`、`VersionController`、`frontend/package.json`、`frontend/package-lock.json`、打包模板 `bootstrap.ps1` / `start.sh`、README 与发布 tag 约定全部更新为 **0.2.0 / `v0.2.0`**。

### 2027-01-02 第一轮第三方安全审计整改

- **P0 生产安全启动检查**：新增 `ProductionSecurityGuard`，生产 profile/环境启动时强制校验外部 `SUPERSTAR_SECRET_KEY`（Base64 32 字节）、`prod` profile 启用 `require-external-secret=true`、`DB_USER`/`DB_PASSWORD` 已配置且非 root/空口令/常见弱口令，否则直接阻止启动。
- **P1 短信验证码限流**：新增 Redis 固定窗口 `PublicRateLimiter`（Redis 不可用时本机内存降级）与真实客户端 IP 解析 `ClientIpResolver`（仅信任本机代理的 `X-Forwarded-For`，从右向左取第一个非代理地址，防伪造）；`/api/auth/sms/captcha/new` 每 IP 5 次/分钟、全局 150 次/分钟，`/verify` 每 IP 15 次/分钟、全局 180 次/分钟；失败达到 8 次封禁 10 分钟；`SmsCaptchaService` 增加外部请求并发信号量（4）与原子挑战计数（400）；请求体由 Spring 限制在合理范围，验证坐标严格限定 3 个且必须在 320×160 内。
- **P1 人脸文件解析加固（功能仍默认停用）**：`FaceController` 增加扩展名/魔数校验、图片 12MB / y4m 80MB 大小限制、每用户 3 次/分钟上传限流、同一用户单任务锁、全局转换并发信号量；Python 子进程超时后强制终止进程树；转换改为先写 staging 文件再原子替换，失败不破坏旧文件；清空人脸时限制只删除 `data/face` 下文件。`python-core/tools/prep_face.py` 严格校验 Y4M 头（YUV4MPEG2、宽高/偶数/最大像素、仅 C420 系列、FRAME 标记、完整帧长度）以及图片格式/宽高/总像素/文件大小。
- **P1 公共接口资源限制**：`BackgroundController` 的 `/api/bg`、`/api/bg/raw` 增加每 IP/全局限流；`/raw` 改为流式读取并硬限制响应体 5MB（超出立即中止，413），同时校验图片魔数（JPEG/PNG/WebP/GIF），不再无限缓冲上游响应。
- **P2 XSS / Token**：确认 `frontend/src` 当前不存在 `v-html` / `innerHTML` / `outerHTML` / `insertAdjacentHTML` / `document.write` / `eval` 动态 HTML 注入点；CI 增加静态检查禁止新增这些危险 sink；CSP 收紧为 `script-src 'self'`；Token 仍存 localStorage（为兼容现有登录/ngrok），未来迁移 HttpOnly Cookie 时需同步 CSRF 与 WS ticket 设计。
- **P2 依赖升级与扫描**：前端 Vite 5.4.3 → 8.4.6、`@vitejs/plugin-vue` 5.x → 6.1.2（修复 dev server 相关公告；`npm audit` 0 漏洞）；后端 Spring Boot 3.3.5 → 3.5.16、MyBatis-Plus 3.5.7 → 3.5.19；新增 `.github/dependabot.yml`、CI 的 `npm audit --audit-level=high`、OSV-Scanner 依赖扫描 job（原 OWASP NVD 在线更新因 429 改为本地可选/Maven 插件）与危险 DOM sink 检查。
- **P2 安全审计日志**：验证码限流/封禁/校验失败、越权访问管理员接口、歧义路径、人脸上传限流/超时/失败、背景图超限/限流等均写入 `[security]` 服务端日志（含 IP/UID，敏感 Token/密码/密钥不落日志）。

### 2026-12-25 安全评估报告整改

按安全评估报告（M-01/L-01~05/I-01~05）完成：

- **M-01 配置注入**：`ConfigService` 对全部配置做严格校验与规范化，`SettingsSchema` 按类型/选项/范围校验高级设置值，拒绝换行/控制字符、未知/敏感键、非法 `courseIds`、非法 AI 模型/base_url；`network.proxy` 已从普通用户高级设置移除（仅服务端管理员通过 `SUPERSTAR_HTTP_PROXY` 配置，普通配置里的旧 proxy 不再生效，除非管理员显式设置 `SUPERSTAR_ALLOW_CONFIG_PROXY=1`）；`IniBuilder` 渲染前再次校验控制字符、节名/键名和值范围；Python `browser._resolve_chrome` 只接受可信 Chrome/Chromium/Edge 可执行文件名（注入的任意 exe 会被忽略）；`VisionCfg.usable` 增加公网地址校验（私有/环回/链路本地/元数据地址拒绝，管理员可用 `SUPERSTAR_VISION_ALLOWED_HOSTS` 显式白名单）。
- **L-01**：`/api/version` 移出匿名白名单，仅登录后可访问且只返回最小版本字段。
- **L-02**：登录失败响应不再返回 `detail` traceback/绝对路径；`LoginService.pump` 服务端记录原始详情但对外只发安全事件，异常退出提示改为通用文案；登录状态接口和 WebSocket 事件都过滤 `detail/traceback/stack/cookies`。
- **L-03**：`/api/auth/login`、`/sms/start`、`/qr/start` 返回高熵 `wsTicket`；`/ws/login/{loginId}` 握手必须同时匹配 `loginId + wsTicket`（常量时间比较，10 分钟/会话 TTL），仅凭 loginId 无法订阅；`lastByRoom` 缓存增加 10 分钟 TTL、登录结束/取消清理并定时回收；登录 WS 不再广播或缓存 cookies。
- **L-04**：`AuthInterceptor` 先拒绝分号/matrix 参数、编码斜杠/反斜杠/NUL、双斜杠/点段等歧义路径（400），再按解码规范化路径判断管理员前缀；管理员/配额/健康等 handler 额外强制 `authType=admin`。
- **L-05**：短信 `verify` 服务端按会话限次（最多 5 次、最小间隔 500ms），超限销毁会话并要求重新获取验证码。
- **I-01**：管理员 `PUT /api/admin/settings` 仅允许 7 个种子键，按 number/boolean/text 校验类型、范围、长度并拒绝换行/控制字符；先整体校验再写库。
- **I-02**：`QuotaService.asInt` 严格整数解析：小数（如 1.9）、非数字字符串不再静默截断/回落默认值，直接 400。
- **I-03**：移除公开的 `/api/courses/debug` 调试接口。
- **I-04**：管理员登录模式 `mode=admin` 只在账号是配置的管理员账号（或既有管理员且未配置管理员账号）时签发 admin 类型令牌，普通用户不能领取 admin_token。
- **I-05**：`application.yml` 已移除默认数据库账号/口令；仓库工作区内旧 `data/`、`backend/data/`（历史 Cookie、secret.key、人脸缓存）与 `backend/run*.out` 已移出源码树备份到 `R:\DeepSeekWorkspace\SuperStar\security_cleanup_backup_20261225\`（未删除，需评估旧 Cookie/密钥是否还需要后自行销毁；`dist\SuperStarWeb\data` 运行中数据未动）；若旧数据曾使用默认口令/旧 secret.key，请尽快轮换数据库密码并迁移旧加密数据。
- **I-06（未升级，留作持续项）**：Spring Boot 3.3.5/Tomcat 10.1.31 等组件版本偏旧但未证实可利用 CVE，本次未贸然跨版本升级依赖；后续按官方维护版本安排升级与回归测试。

### 图片题（带图/看图作答）说明

- 文本 DeepSeek（deepseek-chat/deepseek-reasoner）只能处理文字，**不能识图**；本地 RapidOCR/ddddocr 只能把截图里的文字读出来，不能识别“图中是什么植物/结构/图表趋势”这类视觉语义。
- Python Core 自带独立的视觉答题通道 `superstar/vision.py`（OpenAI 兼容 `/chat/completions`，多模态模型）；Web 版现在把识图 AI 配置放在**用户端「高级设置」页面**（每个用户独立保存，只影响自己的任务）：
  - 登录后进入「高级设置」→「识图 AI（视觉模型）」卡片；
  - 填写接口 Base URL（示例：`https://dashscope.aliyuncs.com/compatible-mode/v1`）、视觉模型名称（如 `qwen-vl-max`）、API Key，点击「保存识图 AI 配置」；
  - API Key 加密保存在该用户账号配置中，前端只显示掩码；修改地址/模型时 Key 留空即保持不变；可随时点「清除识图配置」停用；
  - 后端提供 `POST /api/ai/vision`（保存）与 `DELETE /api/ai/vision`（清除），执行任务时按任务所属用户回填 `[vision]`，不把 Key 写进保存的任务 ini 快照；不再使用服务端 `VISION_*` 环境变量。

  - 其他示例：OpenAI 兼容视觉模型（如 `gpt-4o-mini` 等）或本地 Ollama 的 OpenAI 兼容视觉模型；实际模型名/网关路径以你使用的服务为准。
  - 安全限制：视觉端点只允许公网 http(s) 主机，私有/环回/元数据地址默认拒绝（Java 保存时校验 + Python 请求前再校验）；如使用本机 Ollama 等，需要服务端管理员额外设置 `SUPERSTAR_VISION_ALLOWED_HOSTS=127.0.0.1`（逗号分隔白名单）。
  - 配置后，题干/选项中出现 `[图片]`、`[图]`、`【图片】`、`[image]`，或 DOM 抓到真实 `<img>` 的题目会带本题截图交给视觉模型识别；纯文字题仍走原 DeepSeek 文本通道。
  - **未配置视觉模型时**：图片题会被明确标记为「未配置图片识别接口，跳过」而不作答，不会拿文本模型硬猜图；作业里若空题预估得分低于阈值仍按原有逻辑阻止提交。
  - 截图依赖 `[ai] ocr_enabled`（默认开启）；如果题目是纯图片且当前页面无法截图，则记为截图失败并跳过。

### 联系管理员（群二维码 / 联系方式二维码）

- 管理员端顶部新增 **「系统设置」** 标签页，内含「群二维码或联系方式二维码图片添加」上传项；支持 PNG / JPG / GIF / WEBP（单张 ≤ 3MB，按文件魔数校验，拒绝 SVG/HTML），上传后存入数据库 `app_contact_qr` 表，可随时替换或删除；
- 普通用户登录后会自动弹出二维码窗口，显示「如果刷课中出现问题或无法解决的困难请扫码反馈」；关闭后可通过用户界面右下角的 **「联系管理员」** 浮动按钮再次打开（每次打开都会获取管理员最新上传的二维码）；
- 管理员尚未上传二维码时不会弹空窗，点击右下角按钮会提示「管理员尚未设置群二维码或联系方式二维码」；
- 相关接口：`GET /api/contact/qr`（登录用户读取）、`GET /api/admin/contact-qr`、`POST /api/admin/contact-qr`（multipart 字段 `file`）、`DELETE /api/admin/contact-qr`（后三者仅管理员 Token 可用）。

上传到 GitHub 前已做处理：

- 数据库连接账号密码改为环境变量占位（`DB_USER` / `DB_PASSWORD`）
- 管理员账号从配置文件移除默认值，优先用环境变量 `SUPERSTAR_ADMIN` / 数据库 `sys_setting.admin_account`
- 测试用例里的手机号已替换为假值
- 本地运行产物（日志、Cookie 缓存、Chrome profile 等）已在 `.gitignore` 中排除
- AI Key 落库加密；加密主密钥默认保存在数据库 `sys_secret`，也可通过 `superstar.secret-key` 使用外部主密钥

部署到公网时请额外注意：

1. 使用独立强密码数据库账号并通过 `DB_USER` / `DB_PASSWORD` 环境变量注入，不要再使用旧的默认口令
2. 不要把 8080 / 5173 / 便携包端口直接暴露公网，前面套一层反向代理 + HTTPS
3. 所有 WebSocket 通道都要求鉴权：任务 / 管理 / 用户通道走一次性 ticket（30 秒、单次有效），登录过程通道 `/ws/login/{loginId}` 必须携带启动接口返回的独立高熵 `wsTicket`；链接里不会出现长期用户 token；跨域 Origin 使用白名单 `superstar.ws-allowed-origin-patterns`（环境变量 `SUPERSTAR_WS_ORIGINS`），同源连接自动允许
4. 管理员账号务必使用你自己的学习通号，不要把真实密码写进任何配置文件
5. 如果对密钥隔离有更高要求，请设置并妥善保管 `superstar.secret-key`，不要把外部主密钥提交到仓库
6. 未登录的登录接口会拉起 Python 子进程，已加单 IP 并发/频率限制与全局登录进程上限（`superstar.login-max-total`、`login-max-per-ip`、`login-rate-per-minute`）；短信发送有服务端限频

---

## 更新记录

见 [docs/CHANGELOG.md](docs/CHANGELOG.md)。当前版本对应核心 `Kanade-2.11 version`。

> **版本发布约定**：GitHub Release 的标签统一使用 `v` + `frontend/package.json` 中的 `version`（当前为 `v0.2.0`）。发布前请先提交并推送本轮修改，再在该提交上打标签并创建 Release，确保页脚默认的「项目源码」和「AGPL-3.0」链接指向包含许可证及对应版本代码的标签。

---

## 托管赞助

Hosting sponsored by Simafri (managed VPS)

---

## License

本项目采用 [GNU Affero General Public License v3.0（AGPL-3.0）](https://www.gnu.org/licenses/agpl-3.0.html) 开源协议。

任何人均可依照该许可证的条款使用、复制、修改和分发本项目，但必须遵守许可证规定的义务，包括在符合条件的网络服务场景下向用户提供对应版本的完整源代码。

本软件按现状提供，不附带任何明示或默示担保。使用者应自行承担使用本软件所产生的风险及责任。
