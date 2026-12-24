# 卡密与额度 API 文档

所有接口都需要登录（`X-Token` 或 `Authorization: Bearer`，与现有接口一致）。`/api/admin/**` 额外要求当前账号 `is_admin=1`；用户侧接口的 `userId` 永远取自登录态，不接受客户端传入。

## 普通用户接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/quota/me` | 返回 `enabled`（卡密系统开关）、`quotaEnforced`、`limits`（windowHours/maxLaunches/maxCourses）、`launches`（confirmedCount/reservedCount/recentCount/remaining）、`grants`（各额度授权 total/used/reserved/available）、`redemptions`（本人卡密兑换列表：`cardId` 卡密ID、`cardQuota` 卡密额度、`cardType`、`targetId/targetLabel`、`redeemTime` 兑换时间、`issuedAt` 发卡时间、`codeMask`）、`ledger`（最近 100 条） |
| POST | `/api/quota/redeem` | body `{code}`；同一卡密只能成功一次；返回 `{ok,grantId,quotaType,quotaAmount,targetId,targetLabel}`。开关关闭返回 403；已兑换 409；禁用/作废/过期/不存在/格式错误返回 400/404 与明确中文错误 |

## 管理员：卡密系统开关

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/redeem/config` | 返回 `{enabled}` |
| PUT | `/api/admin/redeem/config` | body `{enabled:true/false}`；持久化到 `sys_setting.redeem_system_enabled`，并写 `quota_audit_log`（管理员 ID、前后状态、时间） |

## 管理员：批次 / 卡密

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/redeem/batches` | 历史批次、总数/已兑/未兑/禁用数、状态、有效期。开关关闭仍可查看 |
| POST | `/api/admin/redeem/batches` | body `{userId, name, cardType:GENERAL/COURSE/SECTION, quotaAmount, targetId?, targetLabel?, count, expiresAt?}`；`userId` 必填，可以是具体用户 ID，也可以传 `0`/`"ALL"`（或 `bindAll:true`）表示**全部用户**（仅 GENERAL/SECTION 允许，COURSE 必须具体用户）。具体用户时后端从 `app_user` 读取账号快照，批次与每张卡密绑定 `bound_user_id / bound_account / issued_at`；全部用户时 `bound_all_users=1`、`bound_user_id=null`，任何登录用户都可兑换但每张仍只能成功一次（先到先得，兑换后状态 REDEEMED 即已失效，其他人返回 409）。`GENERAL` 表示通用额度；`COURSE` 的 `targetId` 必须是具体课程 stable key、`targetLabel` 为课程名称；`SECTION` 的 `targetId` 仅允许 `video/document/quiz/homework`，未传显示名时后端自动补中文额度名；**原始卡密仅在此响应 `cards` 中返回一次**，服务端只保存 SHA-256 摘要与脱敏掩码；开关关闭返回 403 |
| POST | `/api/admin/redeem/batches/{id}/void` | 作废批次：仅将 UNUSED 卡密置 DISABLED；已兑换记录与已发额度不受影响 |
| GET | `/api/admin/redeem/cards?batchId=&status=&code=` | 卡密列表/查询（只返回脱敏 `codeMask`、所属批次、兑换人/时间、状态；支持输入完整卡密精确查询，但响应不返回明文） |
| POST | `/api/admin/redeem/cards/{id}/disable` | 禁用未兑换卡密；已兑换卡密不能禁用，只能通过管理员调整/退款处理 |

卡密兑换绑定校验：`POST /api/quota/redeem` 时，具体用户卡密必须由绑定的用户本人（`bound_user_id` 匹配且登录账号 `cx_username` 与 `bound_account` 匹配）兑换，其他用户拿到卡密会 403 且卡密保持 UNUSED；全部用户卡密（`bound_all_users=1`）任何登录用户都可以兑换，但事务内锁卡 + 条件 `UNUSED→REDEEMED` 更新，只有第一个用户成功，其他用户返回 409 且不再增加额度；旧版本生成、未绑定用户的卡密不允许再兑换（需管理员按目标用户重新签发），避免卡密被捡漏盗用。

指定课程额度（`cardType=COURSE`）额外约束：必须先提供绑定用户 `userId`；后端会调用课程服务读取该用户的学习通课程列表（与 `GET /api/admin/users/{id}/courses` 同源），`targetId` 必须精确匹配列表中的某个课程 `key`，否则返回 400「所选课程不在绑定用户的课程列表中」；`targetLabel` 会被后端强制覆盖为课程列表中的真实课程名称。课程列表读取失败/为空时返回 400，禁止签发，不提供手填兜底。

`cardType=COURSE` 时 `quotaAmount` 必须为 `1`（单张卡密固定 1 门该课程额度），否则后端返回 400；通用额度与板块额度仍支持任意正整数门数。

## 管理员：用户额度 / 任务限制

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/quota/users/{id}` | `limits`、`launches`、`grants`、`ledger`（最近 200 条）、`recentLaunches`、`refundTasks`（该用户有额度消费明细的 taskId/grantId 去重列表，供退款关联任务下拉选择） |
| PUT | `/api/admin/quota/users/{id}/limits` | body `{windowHours,maxLaunches,maxCourses}`；`maxLaunches/maxCourses=0` 表示不限制；修改立即生效，历史确认启动记录保留并按新窗口重新统计 |
| POST | `/api/admin/quota/users/{id}/grant` | body `{quotaType,targetId?,targetLabel?,amount,reason}`；增加一份新授权，写 `ADMIN_GRANT` 流水与审计 |
| POST | `/api/admin/quota/users/{id}/deduct` | body `{grantId? 或 quotaType+targetId, amount, reason}`；只能扣可用额度（不动物业已消耗/预占），写 `ADMIN_DEDUCT` 流水 |
| POST | `/api/admin/quota/users/{id}/refund` | body `{grantId, amount, reason, taskId?}`；减少已消耗额度并返还为可用额度，独立 `REFUND` 流水，不删除原消费记录；可把关联 taskId 的消费明细标为 REFUNDED |
| GET | `/api/admin/quota/tasks/{id}/details` | 任务额度消费明细：每门课程 `courseId`、选择板块 `modules`、`quotaType/targetId/grantId/quantity/status`（RESERVED/CONSUMED/RELEASED/REFUNDED） |

## 列表删除 / 隐藏接口

| 方法 | 路径 | 说明 |
|---|---|---|
| DELETE | `/api/quota/redemptions/{cardId}` | 用户从自己的「卡密兑换列表」隐藏该记录（只改 `user_hidden=1`，卡密/授权/流水/管理员端仍保留） |
| DELETE | `/api/quota/ledger/{ledgerId}` | 用户从自己的流水列表隐藏（`user_hidden=1`，管理员端与数据库审计仍保留） |
| DELETE | `/api/admin/redeem/batches/{id}` | 管理员删除批次：无任何已兑换卡密时物理删除（连同未兑换/已禁用卡密）；含已兑换记录时改为管理员端软删除隐藏（`admin_deleted=1`、批次 VOIDED、未兑换卡密禁用），已兑换账目/额度/流水/用户记录保留 |
| DELETE | `/api/admin/redeem/cards/{id}` | 管理员删除卡密：未兑换/已禁用物理删除；已兑换（REDEEMED）从管理员列表软删除隐藏（`admin_deleted=1`），数据库账目/额度来源/用户兑换记录保留 |
| DELETE | `/api/admin/redeem/batches` | 一键删除全部历史批次：无兑换记录的物理删除，含已兑换记录的软删除隐藏；返回 `deletedBatches` |
| DELETE | `/api/admin/redeem/cards?batchId=&status=&code=` | 一键删除卡密列表（可按当前筛选条件）：未兑换/已禁用物理删除，已兑换软删除隐藏；返回 `deletedCards` |
| DELETE | `/api/admin/quota/grants/{id}` | 管理员删除未使用额度授权（`used=0 && reserved=0` 才可，软删除 `deleted=1`，流水仍保留）；已消耗/预占返回 400 |
| DELETE | `/api/admin/quota/ledger/{id}` | 管理员从管理端流水列表隐藏（`admin_hidden=1`，数据库审计与用户端仍保留） |
| DELETE | `/api/admin/quota/launches/{id}` | 管理员删除已释放（RELEASED）的预占记录；RESERVED/CONFIRMED 用于统计与审计，返回 400 |

任务删除已改为双侧软删除：`DELETE /api/tasks/{id}` 仅置 `task.user_deleted=1`（用户列表隐藏，管理员仍可见）；`DELETE /api/admin/tasks/{id}` 仅置 `task.admin_deleted=1`（管理员列表隐藏，用户仍可见）；同一任务被双方都删除后才物理删除任务与日志。运行中/排队中的任务需先停止才能删除。

## 任务创建接口（既有接口的新行为）

`POST /api/tasks` 与管理员代开 `/api/admin/users/{id}/tasks` 都在同一事务中：插入任务 → 解析 `course_ids` 与板块 → 校验单次课程数 → 检查滑动窗口启动次数 → 计算整案额度计划并预占 → 预占启动名额。失败时返回中文错误（400 课程数/课程/板块不合法，429 启动次数上限，402 额度不足）并整体回滚，不留下任务或预占。
