# 更新记录（Web 服务）

版本号跟随 Python 核心：核心 `Kanade-2.11` 对应本服务这一批改动。
每个版本按「功能 / 修复 / 安全」分组记录，一行一条。

## 0.2.0（第二轮安全加固与 CI 修复）

- **版本**：后端 pom / application.yml app-version / VersionController / 前端 package.json 与 lock / 打包模板 / README 发布约定统一升级为 `0.2.0`（Release tag `v0.2.0`）。
- **安全（第二轮评估整改）**：`GET /api/courses` 增加每用户频率限制、单用户锁与全局 bridge 并发信号量（默认 2）；QR/短信/密码登录分别设置独立全局配额与 TTL（QR 3 个/90s、短信 8 个/300s、密码 180s）；`ClientIpResolver` 默认不信任转发头，仅显式配置受控代理才解析 XFF，后端默认仅监听 127.0.0.1；Vision Base URL 统一 DNS 解析拒绝私网/保留/元数据并禁重定向；`GlobalExceptionHandler` 将 400/405/413/415 正确映射不再刷 ERROR 堆栈；`PUT /api/config` 顶层白名单+递归合并更新；Token 增加绝对过期（默认 24h）与 `/api/auth/logout` 吊销；JSON 请求体 256KB 上限 + Jackson 嵌套深度 64 限制。
- **安全（依赖与 CI）**：logback 升级 1.5.38，Vite 8.4.6 + plugin-vue 6.1.2，npm audit 0；CI 用官方 OSV-Scanner 替代 NVD 429 的 OWASP 在线 job（保留 npm audit 阻断与 Maven OWASP 插件），Dependabot 忽略不兼容的 Spring Boot 4.x/前端大版本自动 PR。
- **测试**：新增 Token 过期/无到期时间 401、XFF 伪造/空信任默认、Vision 十进制/十六进制/localhost./nip.io 绕过、配置未知顶层键等回归用例；后端测试全部通过，Python prep_face 安全测试保持通过。

## 0.1.5（版本统一更新）

- 联系管理员 / 系统设置：管理员端新增「系统设置」标签页，支持上传「群二维码或联系方式二维码图片添加」（PNG/JPG/GIF/WEBP，≤3MB，按文件头魔数校验、拒绝 SVG/HTML；存储于新表 `app_contact_qr`，仅管理员 Token 可上传/删除）；用户登录后自动弹窗显示二维码及「如果刷课中出现问题或无法解决的困难请扫码反馈」，用户端右下角新增「联系管理员」浮动按钮可随时重新打开最新二维码；接口 `GET /api/contact/qr`（登录用户）、`GET/POST/DELETE /api/admin/contact-qr`（管理员）。
- 图片题支持：`Question.has_image` 现在同时识别 DOM 抓到的 `imgs` 与题干/选项里的 `[图片]/[图]/【图片】/[image]` 占位文字，避免占位题被误送给纯文本 DeepSeek；识图 AI 配置已移到用户端「高级设置」页面（每用户独立保存 `vision.base_url/model/api_key`，API Key 使用 SecretCipher 加密存库、只回显掩码；接口 `POST/DELETE /api/ai/vision`），执行任务时按任务所属用户注入 `[vision]`，不写入数据库任务 ini、不使用服务端 VISION_* 环境变量；URL 保存时 Java 校验 + Python 请求前 SSRF 公网校验；未配置时图片题明确跳过不猜测；本地 RapidOCR 仅做文字提取，不负责识别植物/图表语义。
- 安全评估报告整改（2026-12-25）：M-01 配置注入全链路修复（ConfigService/SettingsSchema 严格类型与范围校验拒绝换行/控制字符/非法 courseIds/未知键；IniBuilder 防御；移除普通用户 network.proxy；Python Chrome 可执行文件白名单 + Vision base_url 公网校验 + 代理环境变量门控）；L-01 `/api/version` 需登录且最小化；L-02 登录失败 detail/traceback/cookies 全链路脱敏；L-03 登录 WS 增加独立高熵 wsTicket 握手、缓存 10 分钟 TTL/清理、不广播 cookies；L-04 鉴权路径规范化拒绝分号/编码绕过、handler 强制 authType=admin；L-05 短信验证最多 5 次/500ms 间隔；I-01 系统设置白名单与类型/换行校验；I-02 额度整数严格解析拒绝小数；I-03 公开 `/api/courses/debug` 下线；I-04 普通用户不能领取 admin_token；I-05 移除默认数据库凭据并把仓库运行期残留移到工作区外备份；新增 10 个安全回归测试（Java 56 个、Python 17 个全部通过）。
- Python Bridge 隔离与资源回收加固（2026-12-25）：密码登录改为独立子进程 + 独立 `LoginSession`（验证码队列/取消事件/临时目录均绑定会话，账号密码经 stdin 传入不出现在命令行）；登录 watchdog 超时/停止时强制结束登录子进程及其资源，子进程带父进程存活监控避免孤儿；`TaskExecutionContext` 绑定任务临时目录与启动 ACK，ACK 必须同时匹配 taskId+executionId（Java `start_ack` 已补 taskId）；check/progress 使用 `TemporaryDirectory` 上下文即用即清，task/login 临时目录统一注册在任务/登录完成、失败、退出时清理，不触碰 Java 持久 Cookie 文件；新增 `python-bridge/tests/test_bridge_context.py` 并接入 CI。
- 管理员手动调整额度改为动态下拉：增加额度按类型动态展示（指定课程从所选学生课程列表下拉读取；板块额度从视频/文档/章节测验/作业下拉选择并自动带出名称，不再手填 targetId/targetLabel）；扣减额度从该学生现有额度授权下拉选择（显示类型、适用范围、可用数量）；退款/返还可选已消耗的额度授权，并从真实消费明细（adminUserQuota 新增 refundTasks）动态选择关联任务，不再要求管理员记忆或手填授权 ID/任务 ID；原因仍必填并记流水。
- 卡密管理删除修复：历史批次/卡密列表的删除按钮此前对已兑换记录返回 400 导致“像没效果”；现未兑换卡密/无兑换批次物理删除，含已兑换记录的批次或已兑换卡密改为管理员端软删除隐藏（新增 `redeem_card_batch.admin_deleted` / `redeem_card.admin_deleted` 字段，保留数据库账目、额度来源、流水与用户兑换记录）；新增「一键删除全部批次」「一键删除全部卡密」按钮及 `DELETE /api/admin/redeem/batches`、`DELETE /api/admin/redeem/cards` 接口。
- 健康监控改版：Admin 页不再每 15 秒 HTTP 轮询，改为首次 HTTP 拉取 + 管理端 WebSocket 实时推送 `health` 事件（默认每 3 秒，可通过 `superstar.health.push-interval-ms` / `SUPERSTAR_HEALTH_PUSH_INTERVAL_MS` 调整）；新增真实 Redis PING 状态/耗时、WebSocket 各通道（用户/管理/任务/登录）连接计数与在线用户数（user/task 通道按用户去重）；`WsMetrics` 只保存在线计数，不写数据库。
- 按项目要求将 Web 版本统一升级为 `0.1.5`：`backend/pom.xml`、`frontend/package.json`、`frontend/package-lock.json`、`application.yml` 的 `app-version`、`/api/version` 运行时版本、打包启动模板中的 jar 名、README 版本引用全部同步为 `0.1.5`。
- 本次仅版本号升级，功能与安全行为与下方 `0.1.1` 加固内容一致；数据库结构与既有配置兼容，无新增迁移，不需清空数据。
- 升级包文件名变为 `superstar-web-0.1.5.jar`，Release tag 约定为 `v0.1.5`；旧版启动脚本若写死旧 jar 名需改用新版 `dist/SuperStarWeb` 或 `dist/release` 分卷中的启动脚本。

## 0.1.1（可靠性与安全加固）

### P0 修复
- **WebSocket 重连**：`frontend/src/ws.ts` 统一用户/管理员/任务三条通道重连引擎；`onopen` 记录 `openedAt` 并重置重试计数；稳定连接 5s 才重置退避；指数退避 0.8s→15s；连续失败 5 次后暂停 60s 低频恢复；监听 `online` 事件恢复；4401/4403 及 ticket 401/403 不重连。
- **stdin 并发写保护**：新增 `BridgeCommandWriter`，TaskService 的 start/start_ack/captcha/deny/check/progress 全部走 `writeCommand/sendCommand`，序列化/写正文/换行/flush 在同一 writer 锁内，不同任务进程各自锁；写入失败记录日志并影响任务失败状态。
- **主密钥管理**：`SecretCipher` 支持外部 `SUPERSTAR_SECRET_KEY`；生产（prod profile / `SUPERSTAR_ENV=production` / `SUPERSTAR_REQUIRE_EXTERNAL_SECRET=true`）缺外部密钥直接启动失败，不再写入业务库 `sys_secret`；开发模式保留原兼容；支持 `SUPERSTAR_SECRET_KEY_PREVIOUS` 多旧密钥解密轮换；新增 `application-prod.yml` 强制独立 `DB_USER/DB_PASSWORD`。
- **Token 摘要安全**：新增 `TokenHashService`，`app_user.token/admin_token` 只存 SHA-256 摘要，启动时把旧明文 Token 原地转摘要（旧会话仍有效）；新 Token 为 SecureRandom 32 字节；每次新登录轮换 Token，重放缓存不重复轮换；管理员 Token 仅允许 `/api/admin/**` 与 `/api/ws/ticket`，用户/管理员/task ticket scope 严格区分；移除前端控制台 Token 前缀输出。
- **前端 XSS/安全头**：保留 localStorage 兼容现有登录流程；未使用 v-html/innerHTML/eval；长 Token 不进 URL；新增 CSP、X-Content-Type-Options、X-Frame-Options、Referrer-Policy 响应头。
- **错误信息保护**：`server.error.include-message/stacktrace/exception` 默认关闭；新增 `GlobalExceptionHandler` 仅返回安全中文提示，5xx/未预期异常统一通用提示，详细堆栈只写服务端日志。
- **默认凭据**：开发模式保留原默认；生产 profile 必须提供 `DB_USER/DB_PASSWORD`，文档要求 MySQL 仅监听本机/内网。

### P1 改进
- **GitHub Actions**：新增 `.github/workflows/ci.yml`（Java Maven test、Python unittest+语法检查、Vue npm ci+build、后端 release jar 测试后打包，含缓存）；`tools/selftest.py` 需要真实 config.ini/学习通 Cookie，CI 说明环境限制不伪造。
- **发布与版本**：`build-release.ps1` 移除 `-DskipTests`；Web/后端/前端版本统一 `0.1.1`，模板启动脚本 jar 名同步；新增 `/api/version`。
- **日志保留与分页**：事件接口支持 `limit`（默认最近 2000，最大 5000）与 `beforeSeq`；新增定时清理普通日志（DEBUG 5 天/INFO-WARN 30 天/ERROR-FATAL 180 天可配置），仅删过期 `type='log'`，不删最终报告与运行中/排队任务事件。
- **健康监控**：新增 `/api/admin/health` 与 Admin「系统健康监控」卡片（15s 刷新）：JVM/磁盘/DB/任务/Python 与 Chrome 后代进程等真实数据；WebSocket 连接数与 Redis 状态暂未接入，显示未检测不伪造。
- **迁移策略**：本版本不自动启用 Flyway（现有 schema/SchemaMigrator/Service 迁移并存，直接自动基线接管风险高），继续幂等启动迁移并新增 Token 摘要迁移；Flyway 统一迁移列为后续计划，绝不重建现有库。

## 卡密与用户额度系统（未发布）

### 功能
- **多类型卡密**：GENERAL 通用课程额度 / COURSE 指定课程额度（stable course key）/ SECTION 指定板块额度（video/document/quiz/homework）；管理员后台「卡密与额度管理」支持批量签发（1~5000）、生成后一次性显示/下载 TXT/CSV、脱敏查询、单张禁用、批次作废（仅未兑换）。
- **统一额度账户**：`user_quota_grant` 独立授权（total/used/reserved）、`user_quota_ledger` 全流水（GRANT/RESERVE/CONSUME/RELEASE/REFUND/ADMIN_GRANT/ADMIN_DEDUCT）、`task_quota_usage` + `task_quota_detail` 任务逐课程/板块/授权明细；管理员可查看、增加、扣减、退款/返还（必须原因，独立流水，不删原消费）。
- **方案 B 额度优先级**：SECTION → COURSE → GENERAL；纯计算 `QuotaPlanner` 生成完整计划，任一板块/课程不足整案作废回退下一优先级，绝不混扣。
- **任务使用限制**：每用户 `task_window_hours` / `task_max_launches` / `task_max_courses`（旧用户默认 24 / 0不限 / 0不限）；真实滑动窗口按确认启动时间统计；排队/预占不消耗次数，确认 TASK_STARTED 才正式计数；修改限制立即生效且保留历史启动记录。
- **Python Core 启动确认握手**：Java `start` 带 `taskId/executionId`；Python 初始化完成发出 `task_started` 并等待 `start_ack`，收到 ok=true 才进入 Runner 真正执行；Java 在确认事务里把额度 RESERVED→CONSUMED、task_launch RESERVED→CONFIRMED 并写流水与 `task.started_at`。
- **预占/释放/对账**：提交任务同事务预占额度+启动名额；确认前失败/超时/取消/删除释放并写 RELEASE；确认后失败/取消不自动退款；启动对账与服务每 5 分钟回收过期/孤儿预占（默认 24h TTL，可配置）。
- **卡密系统独立开关**：默认关闭，持久化 `sys_setting.redeem_system_enabled`，后端强制校验并写 `quota_audit_log`；关闭时禁止签发/兑换但历史仍可查、已发放额度仍可消费；无额度老用户在关闭时保持旧行为兼容。
- **用户端**：「我的任务」页顶部「我的额度与卡密兑换」显示通用/各指定课程/板块余额、最近窗口启动次数与剩余、单次最多课程数、兑换卡密、兑换记录、个人流水（仅本人）。
- **管理员端**：Admin 新增「卡密与额度管理」标签页：开关、批次、卡密、用户额度/流水/启动记录、任务限制、手动增减/退款。

### 数据库变化
- `app_user` 新增 `task_window_hours INT NOT NULL DEFAULT 24`、`task_max_launches INT NOT NULL DEFAULT 0`、`task_max_courses INT NOT NULL DEFAULT 0`；**原 `app_user.quota` 语义保持不变（同时活跃任务数上限）**。
- `task` 新增 `execution_id VARCHAR(64)`（唯一索引）、`started_at DATETIME`；启动时自动给旧 PENDING 任务补 executionId。
- 新增表：`redeem_card_batch`、`redeem_card`、`user_quota_grant`、`user_quota_ledger`、`task_quota_usage`、`task_quota_detail`、`task_launch`、`quota_audit_log`。
- 提供 `docs/migration-quota.sql`（MySQL 8 可重复执行、不删旧数据），`schema-mysql.sql` 同步更新；应用启动也会幂等补表/补列/seed 开关=0。

### 兼容性与安全
- 课程列表去重修复：学习通同一门课可能返回多个教学班（相同 courseId、不同 clazzId，例如遗传学/高等数学）；Python Core `list_courses()` 与 bridge、后端 `CourseService` 三层按 `courseId` 合并，只保留 `clazzId` 较大的较新班级；不同 courseId 的同名课程不会误合并。用户端和管理员端读取课程列表均生效。
- 卡密签发必须绑定用户：批次与卡密新增 `bound_user_id / bound_account / issued_at`，管理端创建批次必选用户；兑换时后端校验绑定用户 ID 与账号快照，非绑定用户即使持有卡密也 403 且不改变卡密状态；旧版未绑定卡密不再允许兑换，需按用户重新签发。用户端「我的卡密兑换列表」展示卡密ID、卡密额度、兑换时间等，方便自查。
- 新增「全部用户」签发对象：批次与卡密新增 `bound_all_users`（0/1）；管理端绑定用户下拉新增「全部用户」，通用/板块额度可选择全部用户（指定课程额度仍必须选具体用户）；全部用户卡密任何登录用户均可兑换，但事务行锁 + 条件状态更新保证每张只能成功兑换一次，兑换后立即变为 REDEEMED（界面显示「已兑换（已失效）」），其他用户再兑换返回 409 且不发放额度。
- 卡密有效期截止时间校验：签发时 `expiresAt` 必须晚于当前发卡时间（后端 400 拒绝早于/等于；管理端 datetime-local 增加 min 且提交前校验），已兑换/过期规则不变。
- 卡密系统开关改为额度校验总开关：`quotaEnforced` 只取决于 `redeem_system_enabled`，不再因用户已有额度授权而在关闭时继续校验/扣费；关闭时所有用户启动任务不预占不扣除课程额度，已有额度余额原样保留，重新开启后恢复原本规则。
- 任务双侧软删除：`task` 新增 `user_deleted / admin_deleted`；用户删除自己的任务仅置 `user_deleted=1`（管理员端仍可见），管理员删除仅置 `admin_deleted=1`（用户端仍可见），双方都删除后才物理删除任务与日志；运行中/排队中任务不可直接删除（先停止）。用户任务列表新增每行删除按钮，管理员/用户批量清理遵循同样规则。
- 卡密与额度列表删除按钮：管理端批次（无已兑换可删，有已兑换拒绝保留账目）、卡密（未兑换/已禁用可删，已兑换拒绝）、额度授权（未使用可软删除，已消耗/预占拒绝）、流水（管理员端隐藏 `admin_hidden`）、启动记录（仅 RELEASED 可删，CONFIRMED/RESERVED 拒绝）；用户端卡密兑换列表/额度流水列表支持单侧隐藏删除（`user_hidden`，管理员端与数据库审计保留）。`user_quota_grant.deleted`、`redeem_card.user_hidden`、`user_quota_ledger.user_hidden/admin_hidden` 已加入自动迁移与 SQL。
- 管理端签发表单按额度细分：通用额度 / 指定课程额度 / 板块额度；指定课程从绑定用户的课程列表下拉选择具体课程（显示课程名 + stable key，带出目标名称，读取失败可手填 key）；板块额度用四个独立按钮细分视频额度、文档额度、章节测验额度、作业额度；后端严格校验板块枚举、课程 key 与通用额度不得带目标，并自动补板块中文显示名。
- 指定课程额度收紧：未选择绑定用户时禁用「指定课程额度」；课程只能从绑定用户学习通课程列表下拉选择，移除手填课程 key 兜底；读取失败/课程为空时禁止签发并提示用户重新登录；后端创建批次时再次读取绑定用户课程列表校验课程归属，并强制以课程列表中的真实课程名覆盖 targetLabel。
- 指定课程额度的单张额度固定为 1 门：管理端选择指定课程额度后额度输入框禁用并固定为 1，后端拒绝 `COURSE + quotaAmount != 1`；需要多次使用同一课程请签发多张卡密。通用/板块额度仍可填写多门。
- 用户端新增独立底部/顶部导航「卡密兑换」标签页（位于「高级」旁边），集中展示我的额度、卡密兑换输入、卡密兑换列表与流水；不再混在「我的任务」页面里。
- 向导课程选择修复：已保存的 `course_ids` 与当前去重后的课程列表对齐并去重，去重后不再出现“只看到一门课但已选 2 门”的幽灵选择。
- 板块额度测试修复：向导默认只勾选「视频」板块（文档/章测/作业需用户按本次额度自行勾选）；提交 `do_document=false` 时后端同步关闭历史配置可能残留的 `do_audio`，避免只兑换视频板块卡却因隐藏的文档/音频标志被要求额外扣文档额度；额度不足错误信息改为列出具体缺口（如「视频额度需要 1 可用 1、文档额度需要 1 可用 0」、缺少指定课程额度、通用额度缺口）以及当前任务所选板块。
- 卡密与额度管理/用户卡密兑换页面所有列表统一分页（每页 8 条，带首页/上一页/下一页/末页与总条数），包括批次、卡密、用户额度授权、额度流水、最近启动记录、卡密兑换列表；避免历史记录拖得很长。
- 卡密明文不落库：只存规范化大写去分隔符后的 SHA-256 与掩码；列表/日志不返回完整卡密，原始卡密仅签发响应一次。
- 同一用户额度/卡密/调整操作锁 `app_user` 行并用条件更新，防并发超额；卡密兑换 `FOR UPDATE` + 条件状态更新，一卡只能成功一次。
- 任务 `task_started` 以 `taskId+executionId` 幂等，重复事件不重复扣费；已确认的扣费不因普通失败/取消删除，退款独立记账。
- 旧版 Java 不识别新协议/新表；升级后请使用新版启动脚本，旧 PENDING 任务兼容（无预占记录确认时补 CONFIRMED，不扣课程额度）。

## 2.11

对应核心 `Kanade-2.11 version`。

### 功能
- **全量改 MySQL**：移除 H2 与 profile 分支，`init-mysql.bat` 一键建库建表；`docs/schema.sql` 提供纯结构导出
- **系统设置落库**：新增 `sys_setting` 表（管理员账号、并发上限、重试次数等），`application.yml` 只保留连接与路径
- **管理端代开任务**：选用户 → 读他的课程 → 选板块 → 代开；未配 AI Key 只能开视频/文档
- **代开前校验 cookie**：目标用户登录态失效时直接拒绝，并提示「请让他在用户端重新登录」
- **课程进度预览**：单门/批量扫描剩余任务点（视频/文档/音频），结果写 Redis（`ss:progress:<userId>:<courseKey>`，24h）
- **任务队列**：按优先级排序，支持上移/下移/改优先级，队列位次实时下发给用户
- **板块级封禁**：账号封禁 + 视频/文档/章测/作业独立封禁；封禁时自动停掉该用户在跑的任务
- **管理员任务详情**：与用户端共用同一套四栏 + 日志视图
- **僵尸 Chrome 清扫**：每 3 分钟扫一次，任务已结束的 `chrome-profile-<taskId>-*` 进程直接杀掉；管理端提供 `/api/admin/chrome/sweep`
- **人脸素材按用户存**：上传后同时产出 `<账号>.jpg`（接口提交用）与 `<账号>.y4m`（假摄像头用）
- **移动端布局**：管理页表格改卡片式、板块四按钮等宽一行、导航栏精简、顶部诗句栏（每次刷新随机一首，长句滚动）

### 修复
- 任务结束时不再用进程退出码覆盖已判定的 `FAILED`（此前会显示成「完成」）
- WebSocket 全量接入：任务详情/管理页/用户列表/进度扫描均改推送，取消 3~10 秒轮询
- WS 鉴权改一次性 ticket（30 秒、单次有效），URL 不再出现长期 token
- 单设备登录改为「按设备隔离」：同浏览器多标签不互踢，换设备才失效
- 修掉「任何 401 / WS 断开都自动登出」的旧逻辑，改为只提示
- 人脸自动核验：通过判定改为「遮罩消失 或 可见 video 在播且 t>0.5」，不再被隐藏 video 误判
- 视频接口上报遇 403（E1003）立即降级浏览器真播，并记住该课程
- 播放停滞自愈：JS 播放失败 → CDP 真实点击；连空 24 轮 → 重新导航
- 上传限制放宽到 80MB，超限返回中文提示（此前手机照片直接 500）
- 登录：密码接口通过但校验页异常时，拿到 `_uid` 即按成功处理
- 登录验证码改走网页弹窗（此前在服务端等人手输，必然超时）

### 安全
- 管理员账号从配置文件移到 `sys_setting`，支持 `SUPERSTAR_ADMIN` 环境变量
- 测试用例中的真实手机号替换为假值
- `.gitignore` 排除 `data/`、`target/`、`node_modules/`、日志与临时脚本
- 所有 `/api/**` 均校验归属（`requireOwner`），管理员接口单独校验 `is_admin`

## 2.10

- 项目首次整理为「Python 核心 + Spring Boot + Vue3」三层结构
- 任务进程隔离：每个任务一个 Python 子进程，stdin/stdout 走 JSONL 协议（`docs/PROTOCOL.md`）
- 配额、人脸失败自动重试、验证码回传等基础能力
