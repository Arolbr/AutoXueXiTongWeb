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

1. **准备数据库**：同方式二的第 1 步；也可以在 `backend/src/main/resources/application.yml` 里改连接信息，或用环境变量 `DB_USER` / `DB_PASSWORD` 覆盖。默认连接：

   ```yaml
   jdbc:mysql://127.0.0.1:3306/superstar?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&characterEncoding=UTF-8
   # 默认账号 superstar / superstar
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
   java -jar backend\target\superstar-web-0.1.0.jar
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
A：`application.yml` 里的 `./python-core`、`./python-bridge/bridge.py` 是相对**启动时工作目录**解析的。要么从仓库根目录运行打包后的 jar（`java -jar backend\target\superstar-web-0.1.0.jar`），要么显式设置 `SUPERSTAR_HOME` 和 `SUPERSTAR_BRIDGE` 为绝对路径（或在 `backend` 目录用 `..\python-core` / `..\python-bridge\bridge.py`）。

**Q：刷新课程是空的 / 502？**
A：先在仓库根目录运行 `python python-core\tools\selftest.py`（或 `cd python-core && python tools/selftest.py`）检查 Python 核心依赖和配置，再登录后请求 `/api/courses/debug` 看桥接层返回的原始内容。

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

上传到 GitHub 前已做处理：

- 数据库连接账号密码改为环境变量占位（`DB_USER` / `DB_PASSWORD`）
- 管理员账号从配置文件移除默认值，优先用环境变量 `SUPERSTAR_ADMIN` / 数据库 `sys_setting.admin_account`
- 测试用例里的手机号已替换为假值
- 本地运行产物（日志、Cookie 缓存、Chrome profile 等）已在 `.gitignore` 中排除
- AI Key 落库加密；加密主密钥默认保存在数据库 `sys_secret`，也可通过 `superstar.secret-key` 使用外部主密钥

部署到公网时请额外注意：

1. 改掉 `superstar / superstar` 这个默认数据库密码
2. 不要把 8080 / 5173 / 便携包端口直接暴露公网，前面套一层反向代理 + HTTPS
3. 所有 WebSocket 通道（任务 / 管理 / 用户）都只走一次性 ticket（30 秒、单次有效），链接里不会出现长期 token；跨域 Origin 使用白名单 `superstar.ws-allowed-origin-patterns`（环境变量 `SUPERSTAR_WS_ORIGINS`），同源连接自动允许
4. 管理员账号务必使用你自己的学习通号，不要把真实密码写进任何配置文件
5. 如果对密钥隔离有更高要求，请设置并妥善保管 `superstar.secret-key`，不要把外部主密钥提交到仓库
6. 未登录的登录接口会拉起 Python 子进程，已加单 IP 并发/频率限制与全局登录进程上限（`superstar.login-max-total`、`login-max-per-ip`、`login-rate-per-minute`）；短信发送有服务端限频

---

## 更新记录

见 [docs/CHANGELOG.md](docs/CHANGELOG.md)。当前版本对应核心 `Kanade-2.11 version`。

> **版本发布约定**：GitHub Release 的标签统一使用 `v` + `frontend/package.json` 中的 `version`（当前为 `v0.1.0`）。发布前请先提交并推送本轮修改，再在该提交上打标签并创建 Release，确保页脚默认的「项目源码」和「AGPL-3.0」链接指向包含许可证及对应版本代码的标签。

---

## 托管赞助

Hosting sponsored by Simafri (managed VPS)

---

## License

本项目采用 [GNU Affero General Public License v3.0（AGPL-3.0）](https://www.gnu.org/licenses/agpl-3.0.html) 开源协议。

任何人均可依照该许可证的条款使用、复制、修改和分发本项目，但必须遵守许可证规定的义务，包括在符合条件的网络服务场景下向用户提供对应版本的完整源代码。

本软件按现状提供，不附带任何明示或默示担保。使用者应自行承担使用本软件所产生的风险及责任。
