# SuperStar WebService

把「学习通自动刷课」做成一个 **网页端、多用户、可管理** 的服务：用户在自己浏览器里选课、选板块、看实时进度；管理员统一管理账号、配额、封禁和任务队列。

> 原独立核心仓库 [Arolbr/AutoXueXiTong](https://github.com/Arolbr/AutoXueXiTong) 已停止维护并归档。**当前项目已整合全部核心代码，后续功能开发、问题修复及版本发布均以本仓库为唯一维护入口。**

本项目旨在提供课程学习过程管理与自动化辅助功能。使用者应自行遵守所在学校、平台服务条款及相关法律法规。

---

## 目录

- [它能做什么](#它能做什么)
- [整体架构](#整体架构)
- [先决条件](#先决条件)
- [快速开始（5 步）](#快速开始5-步)
- [管理员怎么设置](#管理员怎么设置)
- [用户怎么用](#用户怎么用)
- [AI 答题配置](#ai-答题配置)
- [高级设置](#高级设置)
- [管理后台](#管理后台)
- [目录结构](#目录结构)
- [常见问题](#常见问题)
- [安全说明](#安全说明)

---

## 它能做什么

| 板块 | 说明 |
|---|---|
| **视频** | 用真实浏览器播放（学习通要求真播），自动倍速、断点续播 |
| **文档 / 音频** | 打开课件并停留足够时长，自动滚动 |
| **章节测验** | 抓题 → AI 作答 → 多轮复查投票 → 自动提交 |
| **作业** | 同章节测验，走作业板块 |
| **人脸 / 扫码核验** | 检测到就停下等你，网页弹整页截图，完成后面板自动继续 |
| **验证码** | 先自动识别，识别不出再弹窗让你手输 |

其他能力：

- 多用户隔离：每个人的学习通账号、Cookie、AI Key、任务完全独立
- 一台设备一个会话：同一账号在别处登录，旧会话会被踢回登录页
- 管理员：配额、封禁（账号级 + 板块级）、任务队列排序、全局并发上限、实时查看任意任务
- 实时进度：四栏（视频/文档/章测/作业）+ 日志，走 WebSocket 推送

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
- **数据库**：所有配置都存在 MySQL 里，按账号唯一（`acc:<学习通账号>`），**不是**每个用户一个 config.ini；AI API Key 以 AES-256-GCM 密文保存到 `app_config`，加密主密钥默认保存到数据库 `sys_secret`（可用 `superstar.secret-key` 外部覆盖），清理 `data` 目录不会丢失已保存的 Key
- **调度部署**：任务并发槽与进程归属目前保存在单个 JVM 内，**只支持单实例部署**；不要把同一个数据库同时接到多个 Spring Boot 实例。多实例调度需要后续引入数据库 / Redis 任务租约机制。

---

## 先决条件

| 软件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | 必须 21+ |
| Maven | 3.9+ | 或用 IDEA 自带的 |
| Node.js | 20+ | 前端构建 |
| MySQL | 8.0 | 唯一数据库，**不支持 SQLite/H2** |
| Python | 3.11+ | SuperStar 核心的运行环境 |
| Chrome | 最新版 | 用于播放视频 |

本仓库已经包含完整的 Web 服务层及 Python 核心执行模块（`python-core/`），无需另外下载独立核心仓库。首次部署时按照环境配置说明安装相应依赖即可。`backend/src/main/resources/application.yml` 中的 `superstar.home` / `superstar.python` / `superstar.bridge` 默认指向仓库内的相对路径，也可按实际环境调整或通过环境变量覆盖。

---

## 快速开始（5 步）

### 1. 建库

双击仓库根目录的：

```bat
init-mysql.bat
```

按提示输入 MySQL 的 **root 密码**，脚本会：

1. 建库 `superstar`（utf8mb4）
2. 建用户 `superstar / superstar` 并只授权这个库
3. 导入 `backend/src/main/resources/schema-mysql.sql` 建表

> 想手动建库也可以用 `docs/schema.sql`（只含表结构，无数据）。

### 2. 配置

编辑 `backend/src/main/resources/application.yml`：

```yaml
spring:
  datasource:
    url: jdbc:mysql://127.0.0.1:3306/superstar?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&characterEncoding=UTF-8
    username: ${DB_USER:superstar}
    password: ${DB_PASSWORD:superstar}

superstar:
  home: ${SUPERSTAR_HOME:./python-core}             # Python 核心（已随本仓库提供）
  python: ${SUPERSTAR_PYTHON:python}                # 你的 Python 解释器
  bridge: ${SUPERSTAR_BRIDGE:./python-bridge/bridge.py}
  pool-size: 2                            # 全局同时运行任务数
  admin-account: ${SUPERSTAR_ADMIN:}      # ← 你的学习通手机号（唯一管理员）
```

`admin-account` 也可以不改文件，用环境变量：

```bat
set SUPERSTAR_ADMIN=你的手机号
```

### 3. 启动后端

```bat
cd backend
mvn spring-boot:run
```

或者打包后运行：

```bat
mvn -DskipTests package
java -jar target/superstar-web-0.1.0.jar
```

看到 `Started Application in x seconds` 就成了，默认端口 **8080**。

### 4. 启动前端

```bat
cd frontend
npm install
npm run dev
```

打开 <http://127.0.0.1:5173>。

> 前端通过 Vite 代理把 `/api`、`/ws` 转发到 `127.0.0.1:8080`，所以不需要额外配跨域。

### 5. 登录

普通用户登录页支持三种方式（均走学习通官方接口）：

- **账号密码登录**：输入手机号/学号 + 学习通密码；
- **验证码登录**：输入学习通绑定手机号 → 完成学习通官方点选验证 → 获取并填写短信验证码；
- **扫码登录**：使用学习通 APP 扫描页面二维码并在手机上确认（二维码过期会自动刷新）。

**管理员登录仍然只保留账号密码方式**，不提供验证码和扫码入口。**第一次用 `admin-account` 里那个账号登录的人会自动成为管理员**（且只有一个管理员）。

---

## 管理员怎么设置

**前提**：`application.yml` 里的 `admin-account` 等于你的学习通手机号。

1. 打开登录页，切到 **「管理员登录」** 标签
2. 用那个账号登录 → 进入管理后台（只有管理功能，没有刷课界面）
3. 如果想让同一个号也能刷课，点右上角 **「切换到刷课」**

管理后台能做的：

| 功能 | 位置 |
|---|---|
| 全局并发上限（同时跑几个任务） | 顶部 |
| 用户列表：配额、封禁、板块级封禁、查看 AI 配置 | 用户管理 |
| 任务队列排序（↑↓ 上移下移 / 改优先级） | 任务队列 |
| 全部任务：中文状态、停止、删除、批量清理、**详情**（实时四栏+日志） | 全部任务 |
| 实时连接状态（WS 连通指示） | 顶部状态条 |

**封禁规则**：

- 被封的账号**连登录都会被拒**，已登录的会话也会立刻 403
- 板块级封禁：禁掉「章节测验」后，用户勾了也建不了任务
- 管理员账号不可被封禁（防止把自己锁在外面）

---

## 用户怎么用

1. **登录** → 进「开始刷课」
2. **选课程**：支持搜索、分页、全选本页
3. **选板块**：视频 / 文档 / 章节测验 / 作业，至少选一个
4. 若勾了章测或作业，会让你先填 **AI Key**（校验通过才继续）
5. 点「开始执行」→ 自动跳到任务详情

任务详情里能看到：

- 四栏进度条（视频会实时走，显示 `已看/总时长`、倍速）
- 实时日志：按 **系统 / 视频 / 文档 / 章节测验 / 作业** 五个板块分开显示，并支持等级配色（DEBUG 白、INFO 蓝、WARN 黄、ERROR 橙、FATAL 红）
- 需要人脸时弹整页截图；需要验证码时弹缩略图让你输入
- 「停止任务」按钮

「我的任务」列表里可以：看状态（运行中/完成/中断/失败/等待中）、查看排队位次、删除记录、批量清理已结束记录。

---

## AI 答题配置

章节测验和作业需要 AI。接口地址固定为 DeepSeek，只需填自己的 Key：

| 模型 | 用途 |
|---|---|
| `deepseek-chat` | Flash，快、便宜 |
| `deepseek-reasoner` | V4-Pro，强、慢一些 |

要点：

- **每个人的 Key 存自己的配置里**（数据库 `app_config`，按 `acc:<账号>` 隔离），互相看不到
- 落库前会用 AES 加密（`SecretCipher`），只有跑任务时才解密回填
- 管理员可以在用户列表里核对该用户是否配了 Key（脱敏显示 `sk-abc…1234`）

---

## 高级设置

「高级」页把 config.ini 里的可调项都做成了开关/下拉，不用手写配置文件：

| 分组 | 项目 |
|---|---|
| video | 播放倍速、后台运行、无进度超时 |
| task | 跳过已完成、截止时间过滤、章节间隔 |
| quiz | 自动提交、最低得分率 |
| ai | 采纳阈值、复查轮数、单题最多复查轮数 |
| runtime | 单课时间上限、非视频泳道是否可切前台 |
| network | 超时、重试次数、代理地址 |

**风控**：触发验证码后如果反复不过，任务会停下并提示你休息一段时间。想降低触发概率，把「章节间隔」调大（8~20 秒）、并发设为 1。

---

## 目录结构

```
SuperStarWebService/
├── backend/                    Spring Boot 服务
│   └── src/main/
│       ├── java/com/superstar/web/
│       │   ├── config/         鉴权拦截器、WebSocket 配置、库结构迁移
│       │   ├── controller/     任务 / 认证 / 配置 / 课程 / 管理 / AI
│       │   ├── entity/         表实体
│       │   ├── mapper/         MyBatis-Plus Mapper
│       │   ├── service/        任务调度、配置、课程、登录、票据
│       │   └── ws/             任务流 / 登录流 / 管理流 WebSocket
│       └── resources/
│           ├── application.yml
│           └── schema-mysql.sql
├── frontend/                   Vue3 + TS + Vite
│   └── src/
│       ├── views/              登录 / 向导 / 任务列表 / 详情 / 高级 / 管理
│       ├── api.ts              所有接口
│       ├── ws.ts               WebSocket（一次性 ticket 鉴权）
│       └── status.ts           状态中文与配色
├── python-bridge/bridge.py     与 Python 核心通讯的 JSONL 桥
├── python-core/                已整合的 Python 核心执行模块（登录、播放、测验、作业等）
├── packaging/                  便携版启动脚本与分卷解压脚本模板
├── build-release.bat           一键构建并生成便携包/Release 分卷（Windows）
├── build-release.ps1           一键构建打包脚本主逻辑
├── docs/
│   ├── PROTOCOL.md             桥接协议
│   ├── CHANGELOG.md            更新记录
│   └── schema.sql              只含表结构的建库脚本
├── init-mysql.bat              一键建库建表
└── README.md
```

---

## 更新记录

见 [docs/CHANGELOG.md](docs/CHANGELOG.md)。当前版本对应核心 `Kanade-2.11 version`。

> **版本发布约定**：GitHub Release 的标签统一使用 `v` + `frontend/package.json` 中的 `version`（当前为 `v0.1.0`）。发布前请先提交并推送本轮修改，再在该提交上打标签并创建 Release，确保页脚默认的「项目源码」和「AGPL-3.0」链接指向包含许可证及对应版本代码的标签。

## 常见问题

**Q：刷新课程是空的 / 502？**
A：先在命令行验证 Python 核心能不能登录（`python tools\selftest.py` 之类），再访问 `/api/courses/debug` 看桥接层返回的原始内容。

**Q：任务一直「等待中」？**
A：并发上限被占满了。管理员把「同时运行上限」调大，或在任务队列里把这条上移。

**Q：任务状态一直是 RUNNING 不动？**
A：老版本遗留问题（进程没退出）。当前版本跑完会立刻落 `DONE`，启动时还会回收僵尸任务。

**Q：视频卡在 0% / 加载中？**
A：多半是这节的页面结构（第一页是 pptx，视频要点卡片才出现）或需要人脸。程序会先尝试点视频卡片，再判断风控页。

**Q：后台一堆 Chrome 进程？**
A：一个 Chrome 实例本身就是十几个进程（渲染器 + GPU + 网络服务）。本版本已做治理：每任务独立 profile、启动清理残留、任务结束按 profile 精确回收并删除目录、7 天前的目录自动清除。

**Q：能不能不用 MySQL？**
A：不能。本项目只支持 MySQL 8。

---

## 安全说明

上传到 GitHub 前已做处理：

- 数据库连接账号密码改为环境变量占位（`DB_USER` / `DB_PASSWORD`）
- 管理员账号从配置文件移除，改用 `SUPERSTAR_ADMIN` 环境变量
- 测试用例里的手机号已替换为假值
- 本地运行产物（日志、旧数据库、Cookie 缓存、Chrome profile）已在 `.gitignore` 中排除

部署到公网时请额外注意：

1. 改掉 `superstar / superstar` 这个默认数据库密码
2. 不要把 8080 / 5173 直接暴露公网，前面套一层反向代理 + HTTPS
3. WebSocket 走一次性 ticket（30 秒、单次有效），链接里不会出现长期 token
4. 管理员账号务必使用你自己的学习通号，不要写进任何配置文件

---

## 托管赞助

Hosting sponsored by Simafri (managed VPS)

---

## License

本项目采用 [GNU Affero General Public License v3.0（AGPL-3.0）](https://www.gnu.org/licenses/agpl-3.0.html) 开源协议。

任何人均可依照该许可证的条款使用、复制、修改和分发本项目，但必须遵守许可证规定的义务，包括在符合条件的网络服务场景下向用户提供对应版本的完整源代码。

本软件按现状提供，不附带任何明示或默示担保。使用者应自行承担使用本软件所产生的风险及责任。
