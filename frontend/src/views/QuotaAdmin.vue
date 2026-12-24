<script setup lang="ts">
import { onMounted, ref, computed, watch } from "vue";
import { api } from "../api";
import PagerBar from "../components/PagerBar.vue";

const msg = ref(""); const error = ref("");
const enabled = ref(false); const switchBusy = ref(false);
const batches = ref<any[]>([]); const cards = ref<any[]>([]);
const users = ref<any[]>([]); const userId = ref<number | null>(null);
const detail = ref<any>({ limits: {}, grants: [], ledger: [], recentLaunches: [], launches: {} });

const form = ref<any>({ name: "", userId: "", cardType: "GENERAL", quotaAmount: 1, targetId: "", targetLabel: "", count: 10, expiresAt: "" });
const generated = ref<{ batchId: number; cards: string[] } | null>(null);
const boundCourses = ref<any[]>([]);
const coursesLoading = ref(false);
const coursesError = ref("");
const boundCoursesUserId = ref<number | null>(null);
const cardFilter = ref<{ batchId: number | ""; status: string; code: string }>({ batchId: "", status: "", code: "" });
const limits = ref({ windowHours: 24, maxLaunches: 0, maxCourses: 0 });
const grantForm = ref({ quotaType: "GENERAL", targetId: "", targetLabel: "", amount: 1, reason: "" });
const deductForm = ref({ grantId: "", amount: 1, reason: "" });
const refundForm = ref({ grantId: "", taskId: "", amount: 1, reason: "" });
const grantCourses = ref<any[]>([]);
const grantCoursesLoading = ref(false);
const grantCoursesError = ref("");
const refundableGrants = computed<any[]>(() => (detail.value.grants || []).filter((g: any) => Number(g.usedQuota || 0) > 0));
const refundTaskOptions = computed<any[]>(() => {
  const gid = Number(refundForm.value.grantId);
  if (!gid) return [];
  const seen = new Set<number>();
  const out: any[] = [];
  for (const t of (detail.value.refundTasks || [])) {
    if (Number(t.grantId) === gid && !seen.has(Number(t.taskId))) {
      seen.add(Number(t.taskId)); out.push(t);
    }
  }
  return out;
});
async function loadGrantCourses() {
  grantCourses.value = [];
  grantCoursesError.value = "";
  if (!userId.value) return;
  grantCoursesLoading.value = true;
  try {
    grantCourses.value = await api.adminUserCourses(userId.value);
    if (!grantCourses.value.length) grantCoursesError.value = "该用户课程列表为空";
  } catch (e: any) {
    grantCoursesError.value = e?.message || "读取课程失败（请确认该用户学习通登录态有效）";
  } finally { grantCoursesLoading.value = false; }
}
function onGrantTypeChange() {
  grantForm.value.targetId = "";
  grantForm.value.targetLabel = "";
  if (grantForm.value.quotaType === "COURSE") loadGrantCourses();
}
function onGrantCoursePick() {
  const c = grantCourses.value.find((x: any) => x.key === grantForm.value.targetId);
  grantForm.value.targetLabel = c?.title || "";
}
function onGrantSectionPick() {
  const s = SECTIONS.find((x: any) => x.v === grantForm.value.targetId);
  grantForm.value.targetLabel = s ? s.l : "";
}
function onRefundGrantChange() {
  refundForm.value.taskId = "";
}
function localInput(d: Date) {
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
}
const expiresMin = ref(localInput(new Date(Date.now() + 60_000)));

// 所有列表统一分页（每页 8 条），避免批次/卡密/流水/启动记录把页面拖得很长
const PAGE_SIZE = 8;
const batchPage = ref(1); const batchPages = computed(() => Math.max(1, Math.ceil(batches.value.length / PAGE_SIZE)));
const pagedBatches = computed(() => batches.value.slice((batchPage.value - 1) * PAGE_SIZE, batchPage.value * PAGE_SIZE));
const cardPage = ref(1); const cardPages = computed(() => Math.max(1, Math.ceil(cards.value.length / PAGE_SIZE)));
const pagedCards = computed(() => cards.value.slice((cardPage.value - 1) * PAGE_SIZE, cardPage.value * PAGE_SIZE));
const grantsList = computed<any[]>(() => detail.value.grants || []);
const ledgerList = computed<any[]>(() => detail.value.ledger || []);
const launchList = computed<any[]>(() => detail.value.recentLaunches || []);
const grantPage = ref(1); const grantPages = computed(() => Math.max(1, Math.ceil(grantsList.value.length / PAGE_SIZE)));
const pagedGrants = computed(() => grantsList.value.slice((grantPage.value - 1) * PAGE_SIZE, grantPage.value * PAGE_SIZE));
const ledgerPage = ref(1); const ledgerPages = computed(() => Math.max(1, Math.ceil(ledgerList.value.length / PAGE_SIZE)));
const pagedLedger = computed(() => ledgerList.value.slice((ledgerPage.value - 1) * PAGE_SIZE, ledgerPage.value * PAGE_SIZE));
const launchPage = ref(1); const launchPages = computed(() => Math.max(1, Math.ceil(launchList.value.length / PAGE_SIZE)));
const pagedLaunches = computed(() => launchList.value.slice((launchPage.value - 1) * PAGE_SIZE, launchPage.value * PAGE_SIZE));
watch(batchPages, (n) => { if (batchPage.value > n) batchPage.value = n; });
watch(cardPages, (n) => { if (cardPage.value > n) cardPage.value = n; });
watch(grantPages, (n) => { if (grantPage.value > n) grantPage.value = n; });
watch(ledgerPages, (n) => { if (ledgerPage.value > n) ledgerPage.value = n; });
watch(launchPages, (n) => { if (launchPage.value > n) launchPage.value = n; });


const SECTIONS = [{ v: "video", l: "视频" }, { v: "document", l: "文档" }, { v: "quiz", l: "章节测验" }, { v: "homework", l: "作业" }];
const BATCH_STATUS: Record<string, string> = { ACTIVE: "生效中", VOIDED: "已作废" };
const CARD_STATUS: Record<string, string> = { UNUSED: "未兑换", REDEEMED: "已兑换（已失效）", DISABLED: "已禁用" };
const OP_LABELS: Record<string, string> = {
  GRANT: "卡密兑换发放", RESERVE: "任务预占", CONSUME: "任务正式扣除", RELEASE: "释放预占",
  REFUND: "退款返还", ADMIN_GRANT: "管理员增加额度", ADMIN_DEDUCT: "管理员扣减额度"
};
const LAUNCH_STATUS: Record<string, string> = { RESERVED: "排队预占", CONFIRMED: "已确认启动", RELEASED: "预占已释放" };
function batchStatusLabel(s: string) { return BATCH_STATUS[s] || s || "未知状态"; }
function cardStatusLabel(s: string) { return CARD_STATUS[s] || s || "未知状态"; }
function opLabel(s: string) { return OP_LABELS[s] || s || "未知操作"; }
function launchStatusLabel(s: string) { return LAUNCH_STATUS[s] || s || "未知状态"; }

async function loadBoundCourses() {
  boundCourses.value = [];
  coursesError.value = "";
  const uid = form.value.userId;
  if (uid !== "" && uid !== null && uid !== undefined && Number(uid) <= 0) { boundCoursesUserId.value = null; return; }
  boundCoursesUserId.value = uid ? Number(uid) : null;
  if (!uid) return;
  coursesLoading.value = true;
  try {
    boundCourses.value = await api.adminUserCourses(Number(uid));
    if (!boundCourses.value.length) coursesError.value = "该用户课程列表为空";
  } catch (e: any) {
    coursesError.value = e?.message || "读取课程失败（可能该用户登录态已失效）";
  } finally {
    coursesLoading.value = false;
  }
}

function onUserChange() {
  form.value.targetId = "";
  form.value.targetLabel = "";
  if (form.value.cardType === "COURSE") loadBoundCourses();
}

function onCardTypeChange() {
  form.value.targetId = "";
  form.value.targetLabel = "";
  if (form.value.cardType === "COURSE") {
    form.value.quotaAmount = 1;   // 指定课程额度按“1 门该课程”签发，不允许填写多门
    if (!form.value.userId || Number(form.value.userId) <= 0) {
      form.value.userId = "";
      boundCourses.value = [];
      coursesError.value = "";
      error.value = "指定课程额度必须选择具体绑定用户，不能选择全部用户；请先在「绑定用户」中选择具体用户";
      return;
    }
    loadBoundCourses();
  }
}

function onCoursePick() {
  const c = boundCourses.value.find((x: any) => x.key === form.value.targetId);
  form.value.targetLabel = c?.title || "";
}

function pickSection(v: string) {
  form.value.targetId = v;
  form.value.targetLabel = SECTIONS.find((s) => s.v === v)?.l || v;
}

async function loadSwitch() { try { enabled.value = (await api.adminRedeemConfig()).enabled; } catch (e: any) { error.value = e.message; } }
async function toggleSwitch() {
  if (!confirm(enabled.value ? "关闭后：不能签发/兑换新卡密；所有用户启动任务暂停校验和扣除课程额度（已发放额度保留，重新开启后继续生效）。确定关闭？" : "启用后：所有用户启动任务都将校验额度（未持有额度需先兑换/由管理员发放）。确定启用？")) return;
  switchBusy.value = true;
  try { await api.adminRedeemConfigSet(!enabled.value); enabled.value = !enabled.value; msg.value = enabled.value ? "卡密系统已启用" : "卡密系统已关闭"; }
  catch (e: any) { error.value = e.message; } finally { switchBusy.value = false; }
}
async function loadBatches() { try { batches.value = await api.adminRedeemBatches(); } catch (e: any) { error.value = e.message; } }
async function loadCards() {
  try {
    const p: any = {}; if (cardFilter.value.batchId) p.batchId = cardFilter.value.batchId;
    if (cardFilter.value.status) p.status = cardFilter.value.status; if (cardFilter.value.code.trim()) p.code = cardFilter.value.code.trim();
    cards.value = await api.adminRedeemCards(p);
    cardPage.value = 1;
  } catch (e: any) { error.value = e.message; }
}
async function createBatch() {
  error.value = ""; msg.value = ""; generated.value = null;
  try {
    if (!form.value.userId && form.value.userId !== 0) { error.value = "请先选择要绑定的用户或全部用户"; return; }
    expiresMin.value = localInput(new Date(Date.now() + 60_000));
    if (form.value.expiresAt && new Date(form.value.expiresAt).getTime() <= Date.now()) {
      error.value = "卡密有效期截止时间不能早于或等于发卡时间，请选择晚于当前时间的日期";
      return;
    }
    if (form.value.cardType === "COURSE") {
      if (!form.value.userId || Number(form.value.userId) <= 0) { error.value = "指定课程额度必须选择具体绑定用户，不能选择全部用户"; return; }
      if (coursesLoading.value) { error.value = "正在读取绑定用户的课程列表，请稍候"; return; }
      if (coursesError.value) { error.value = "读取绑定用户课程失败：" + coursesError.value + "，请让该用户重新登录后再试"; return; }
      if (!form.value.targetId || !boundCourses.value.some((c: any) => c.key === form.value.targetId)) {
        error.value = "请从绑定用户的课程下拉列表中选择具体课程";
        return;
      }
    }
    if (form.value.cardType === "SECTION" && !form.value.targetId) { error.value = "请选择板块额度细分：视频 / 文档 / 章节测验 / 作业"; return; }
    const payload = { ...form.value, expiresAt: form.value.expiresAt || null, targetId: form.value.cardType === "GENERAL" ? "" : form.value.targetId };
    const r = await api.adminRedeemCreateBatch(payload);
    generated.value = { batchId: r.batchId, cards: r.cards };
    const bu = users.value.find((u: any) => u.id === r.boundUserId);
    const boundLabel = bu ? `${bu.account}（${bu.name || "未设置姓名"}）` : r.boundAccount;
    msg.value = r.boundAllUsers
      ? `已生成批次 #${r.batchId}，共 ${r.cards.length} 张，绑定用户：全部用户（所有用户都可以兑换，但每张卡密只能兑换一次，先到先得；兑换后立即标记为已失效）。发卡时间 ${r.issuedAt}。原始卡密只显示这一次，请立即下载/复制保存！`
      : `已生成批次 #${r.batchId}，共 ${r.cards.length} 张，绑定用户 ${boundLabel}，发卡时间 ${r.issuedAt}。卡密只能由该用户兑换；原始卡密只显示这一次，请立即下载/复制保存！`;
    await loadBatches(); await loadCards();
  } catch (e: any) { error.value = e.message; }
}
function downloadGenerated(kind: "txt" | "csv") {
  if (!generated.value) return;
  const rows = generated.value.cards;
  const content = kind === "txt" ? rows.join("\n") + "\n"
    : "card_code,batch_id,type,amount,target\n" + rows.map(c => `${c},${generated.value!.batchId},${form.value.cardType},${form.value.quotaAmount},"${form.value.targetId || ""}"`).join("\n") + "\n";
  const blob = new Blob([content], { type: kind === "csv" ? "text/csv;charset=utf-8" : "text/plain;charset=utf-8" });
  const a = document.createElement("a"); a.href = URL.createObjectURL(blob); a.download = `card-batch-${generated.value.batchId}.${kind}`; a.click(); URL.revokeObjectURL(a.href);
}
async function copyGenerated() {
  if (!generated.value) return;
  try { await navigator.clipboard.writeText(generated.value.cards.join("\n")); msg.value = "已复制全部原始卡密"; } catch { msg.value = "复制失败，请手动下载"; }
}
async function voidBatch(b: any) {
  if (!confirm(`作废批次 #${b.id} 的所有未兑换卡密？已兑换的不会受影响。`)) return;
  try { const r = await api.adminRedeemVoidBatch(b.id); msg.value = `批次已作废，禁用未兑换卡密 ${r.disabledCount} 张`; await loadBatches(); await loadCards(); }
  catch (e: any) { error.value = e.message; }
}
async function disableCard(c: any) {
  if (!confirm(`禁用未兑换卡密 ${c.codeMask}？`)) return;
  try { await api.adminRedeemDisableCard(c.id); msg.value = "卡密已禁用"; await loadCards(); } catch (e: any) { error.value = e.message; }
}
async function deleteBatchRow(b: any) {
  if (!confirm(`删除批次 #${b.id}（${b.name}）？无兑换记录将物理删除；含已兑换记录仅从管理员列表软删除隐藏，账目/流水/用户记录保留。`)) return;
  error.value = ""; msg.value = "";
  try { await api.adminRedeemDeleteBatch(b.id); msg.value = "批次已删除"; await loadBatches(); await loadCards(); }
  catch (e: any) { error.value = e.message; }
}
async function deleteCardRow(c: any) {
  if (!confirm(`删除卡密 #${c.id}（${c.codeMask}）？未兑换/已禁用将物理删除；已兑换卡密仅从管理员列表软删除隐藏，账目/用户记录保留。`)) return;
  error.value = ""; msg.value = "";
  try { await api.adminRedeemDeleteCard(c.id); msg.value = "卡密已删除"; await loadCards(); await loadBatches(); }
  catch (e: any) { error.value = e.message; }
}
async function deleteAllBatches() {
  if (!confirm("一键删除全部历史批次及卡密？未兑换的物理删除；含已兑换记录的仅从管理员列表软删除隐藏，数据库账目/额度/流水/用户记录保留。")) return;
  error.value = ""; msg.value = "";
  try {
    const r = await api.adminRedeemDeleteAllBatches();
    msg.value = `一键删除完成：已处理 ${r.deletedBatches} 个批次（已兑换账目保留）`;
    await loadBatches(); await loadCards();
  } catch (e: any) { error.value = e.message; }
}
async function deleteAllCards() {
  if (!confirm("一键删除当前列表筛选条件下的全部卡密？未兑换/已禁用的物理删除；已兑换的仅从管理员列表软删除隐藏，账目/用户记录保留。")) return;
  error.value = ""; msg.value = "";
  try {
    const p: any = {}; if (cardFilter.value.batchId) p.batchId = cardFilter.value.batchId;
    if (cardFilter.value.status) p.status = cardFilter.value.status;
    if (cardFilter.value.code.trim()) p.code = cardFilter.value.code.trim();
    const r = await api.adminRedeemDeleteAllCards(p);
    msg.value = `一键删除完成：已处理 ${r.deletedCards} 张卡密（已兑换账目保留）`;
    await loadCards(); await loadBatches();
  } catch (e: any) { error.value = e.message; }
}
async function deleteGrantRow(g: any) {
  if (!confirm(`删除额度授权 #${g.id}？只能删除未消耗且未预占的授权。`)) return;
  error.value = ""; msg.value = "";
  try { await api.adminQuotaDeleteGrant(g.id); msg.value = "额度授权已删除（流水仍保留）"; await loadDetail(); }
  catch (e: any) { error.value = e.message; }
}
async function hideLedgerRow(l: any) {
  if (!confirm("从管理员列表隐藏这条流水？（数据库仍保留完整审计记录，用户端仍可见）")) return;
  error.value = ""; msg.value = "";
  try { await api.adminQuotaHideLedger(l.id); msg.value = "已从管理员列表隐藏"; await loadDetail(); }
  catch (e: any) { error.value = e.message; }
}
async function deleteLaunchRow(l: any) {
  if (!confirm("删除这条启动记录？（只有已释放的预占记录可删除；已确认启动记录用于统计与审计不可删除）")) return;
  error.value = ""; msg.value = "";
  try { await api.adminQuotaDeleteLaunch(l.id); msg.value = "启动记录已删除"; await loadDetail(); }
  catch (e: any) { error.value = e.message; }
}
async function loadUsers() { try { users.value = await api.adminUsers(); } catch (e: any) { error.value = e.message; } }
async function loadDetail() {
  if (!userId.value) return;
  try {
    detail.value = await api.adminUserQuota(userId.value);
    grantPage.value = 1; ledgerPage.value = 1; launchPage.value = 1;
    limits.value = { windowHours: detail.value.limits?.windowHours ?? 24, maxLaunches: detail.value.limits?.maxLaunches ?? 0, maxCourses: detail.value.limits?.maxCourses ?? 0 };
    const gids = new Set((detail.value.grants || []).map((g: any) => String(g.id)));
    if (deductForm.value.grantId && !gids.has(String(deductForm.value.grantId))) deductForm.value.grantId = "";
    if (refundForm.value.grantId && !gids.has(String(refundForm.value.grantId))) { refundForm.value.grantId = ""; refundForm.value.taskId = ""; }
    if (grantForm.value.quotaType === "COURSE") loadGrantCourses();
  } catch (e: any) { error.value = e.message; }
}
async function saveLimits() {
  if (!userId.value) return;
  try { await api.adminUserLimits(userId.value, limits.value); msg.value = "任务限制已保存并立即生效"; await loadDetail(); } catch (e: any) { error.value = e.message; }
}
async function adminGrant() {
  if (!userId.value) return;
  error.value = "";
  if (grantForm.value.quotaType === "COURSE") {
    if (grantCoursesLoading.value) { error.value = "正在读取该用户课程列表，请稍候"; return; }
    if (grantCoursesError.value) { error.value = "读取课程失败：" + grantCoursesError.value; return; }
    if (!grantForm.value.targetId || !grantCourses.value.some((c: any) => c.key === grantForm.value.targetId)) { error.value = "请从该用户的课程下拉列表中选择具体课程"; return; }
  }
  if (grantForm.value.quotaType === "SECTION" && !grantForm.value.targetId) { error.value = "请选择板块额度（视频/文档/章节测验/作业）"; return; }
  if (!String(grantForm.value.reason || "").trim()) { error.value = "请填写调整原因"; return; }
  try { await api.adminUserGrant(userId.value, grantForm.value); msg.value = "额度已增加并写入流水"; grantForm.value.reason = ""; await loadDetail(); } catch (e: any) { error.value = e.message; }
}
async function adminDeduct() {
  if (!userId.value) return;
  error.value = "";
  if (!deductForm.value.grantId) { error.value = "请从下拉列表选择要扣减的额度授权"; return; }
  if (!String(deductForm.value.reason || "").trim()) { error.value = "请填写扣减原因"; return; }
  try { await api.adminUserDeduct(userId.value, deductForm.value); msg.value = "额度已扣减并写入流水"; deductForm.value.reason = ""; await loadDetail(); } catch (e: any) { error.value = e.message; }
}
async function adminRefund() {
  if (!userId.value) return;
  error.value = "";
  if (!refundForm.value.grantId) { error.value = "请从下拉列表选择要退款的额度授权"; return; }
  if (!String(refundForm.value.reason || "").trim()) { error.value = "请填写退款原因"; return; }
  try {
    const p: any = { grantId: refundForm.value.grantId, amount: refundForm.value.amount, reason: refundForm.value.reason };
    if (refundForm.value.taskId) p.taskId = refundForm.value.taskId;
    await api.adminUserRefund(userId.value, p); msg.value = "退款/返还已记录为独立流水"; refundForm.value.reason = ""; refundForm.value.taskId = ""; await loadDetail();
  } catch (e: any) { error.value = e.message; }
}
function typeLabel(t: string) { return t === "GENERAL" ? "通用额度" : t === "COURSE" ? "指定课程额度" : (t === "SECTION" ? "板块额度" : (t || "-")); }
function secLabel(v: string) { const l = SECTIONS.find(s => s.v === v)?.l; return l ? l + "额度" : v; }
const selectedUser = computed(() => users.value.find((u: any) => u.id === userId.value));
const bindUserLabel = computed(() => {
  const u = users.value.find((x: any) => x.id === form.value.userId);
  return u ? `${u.account}（${u.name || "未设置姓名"}）` : "所选用户";
});
// 注意：全部用户在表单里的值是数字 0，不能用 !form.userId 判断（0 会被当成未选择）
const hasBindTarget = computed(() => form.value.userId === 0
  || (form.value.userId !== "" && form.value.userId !== null && form.value.userId !== undefined && Number(form.value.userId) > 0));

onMounted(async () => { await loadSwitch(); await loadBatches(); await loadCards(); await loadUsers(); });
</script>

<template>
  <section class="qa">
    <p v-if="error" class="err">{{ error }}</p>
    <p v-if="msg" class="ok">{{ msg }}</p>

    <div class="card switch-card">
      <div>
        <h3>卡密系统启用状态</h3>
        <p class="hint">默认关闭。关闭时：用户看不到兑换入口、后端拒绝兑换、管理员不能创建批次；所有用户启动任务暂停校验和扣除课程额度（已发放额度保留，重新开启后继续生效）；历史批次与卡密仍可查询。</p>
      </div>
      <div class="switch-side">
        <span class="pill" :class="enabled ? 'on' : 'off'">{{ enabled ? "已启用" : "已关闭" }}</span>
        <button :class="enabled ? 'danger' : 'primary'" :disabled="switchBusy" @click="toggleSwitch">{{ enabled ? "关闭卡密系统" : "启用卡密系统" }}</button>
      </div>
    </div>

    <h3>批量签发卡密</h3>
    <div v-if="!enabled" class="hint">卡密系统当前已关闭，启用后才能创建批次/签发新卡密。</div>
    <div class="form-grid">
      <label>批次名称<input v-model="form.name" placeholder="例如：12月福利卡" /></label>
      <label>绑定用户（必填）
        <select v-model.number="form.userId" @change="onUserChange">
          <option value="">请选择用户（卡密只能由该用户兑换）</option>
          <option :value="0" :disabled="form.cardType === 'COURSE'">全部用户（所有用户都可以兑换；每张卡密仍然只能兑换一次）</option>
          <option v-for="u in users" :key="u.id" :value="u.id">{{ u.account }}（{{ u.name || "未设置姓名" }}）</option>
        </select>
      </label>
      <label>额度类型（细分）
        <select v-model="form.cardType" @change="onCardTypeChange">
          <option value="GENERAL">通用额度（任意课程 / 任意板块）</option>
          <option value="COURSE" :disabled="!form.userId || Number(form.userId) <= 0">{{ form.userId && Number(form.userId) > 0 ? "指定课程额度（从该用户课程下拉列表选择）" : "指定课程额度（请先选择具体绑定用户，不能选全部用户）" }}</option>
          <option value="SECTION">板块额度（细分视频 / 文档 / 章节测验 / 作业）</option>
        </select>
      </label>
      <label>单张额度（门数）
        <input v-model.number="form.quotaAmount" type="number" min="1" :disabled="form.cardType === 'COURSE'" />
        <span v-if="form.cardType === 'COURSE'" class="hint">指定课程额度固定为 1 门（只能用于所选课程 1 次任务；需要更多次请生成多张卡密）</span>
      </label>
      <label v-if="form.cardType === 'COURSE'" class="wide">指定某门课程（下拉数据来源：绑定用户的学习通课程列表）
        <select v-model="form.targetId" @change="onCoursePick" :disabled="coursesLoading || !!coursesError || !boundCourses.length">
          <option value="">{{ coursesLoading ? "正在读取该用户课程…" : (coursesError ? "课程读取失败，无法选择" : (!boundCourses.length ? "该用户课程列表为空" : "请从下拉列表选择具体课程")) }}</option>
          <option v-for="c in boundCourses" :key="c.key" :value="c.key">{{ c.title }}（{{ c.key }}）</option>
        </select>
        <span v-if="coursesError" class="hint err-text">读取绑定用户课程失败：{{ coursesError }}。请让该用户重新登录后再试；读取失败时不能签发指定课程额度。
          <button type="button" class="mini retry" @click="loadBoundCourses">重新读取课程</button>
        </span>
        <span v-else-if="coursesLoading" class="hint">正在读取绑定用户 {{ bindUserLabel }} 的课程列表…</span>
        <span v-else-if="!boundCourses.length" class="hint err-text">该用户课程列表为空，无法签发指定课程额度。</span>
        <span v-else-if="form.targetId" class="hint">已绑定课程：{{ form.targetLabel }} · stable key：{{ form.targetId }}</span>
        <span v-else class="hint">课程只能从绑定用户 {{ bindUserLabel }} 的课程下拉列表中选择；卡密额度只能用于所选这门课（按 stable key 精确匹配）。</span>
      </label>
      <div v-if="form.cardType === 'SECTION'" class="wide subpick">
        <div class="subpick-title">板块额度细分（四选一，单张卡密只针对所选板块）</div>
        <div class="section-pick">
          <button v-for="s in SECTIONS" :key="s.v" type="button" class="sec-opt"
                  :class="{ active: form.targetId === s.v }" @click="pickSection(s.v)">
            <strong>{{ s.l }}额度</strong><small>{{ s.v }}</small>
          </button>
        </div>
        <span class="hint" v-if="form.targetId">已选：{{ SECTIONS.find(s => s.v === form.targetId)?.l }}额度（仅当课程勾选该板块时消耗 1 门）</span>
        <span class="hint" v-else>请选择视频额度、文档额度、章节测验额度或作业额度</span>
      </div>
      <div v-if="form.cardType === 'GENERAL'" class="wide quota-kind-note">
        <strong>通用额度：</strong>不限制课程与板块，每选择 1 门课程消耗 1 门通用额度。
      </div>
      <label v-if="form.cardType === 'COURSE'">目标显示名称（自动带出，可选修改）<input v-model="form.targetLabel" placeholder="例如：大学英语" /></label>
      <label>生成数量<input v-model.number="form.count" type="number" min="1" max="5000" /></label>
      <label>兑换有效期截止（可选，必须晚于发卡时间）<input v-model="form.expiresAt" type="datetime-local" :min="expiresMin" /><span v-if="form.expiresAt" class="hint">到期后未兑换的卡密将无法兑换（提示已过期）</span></label>
    </div>
    <div class="bar"><span class="hint">选择具体用户时只有本人可兑换；选择全部用户时所有用户可兑换但每张仍只能兑换一次。</span><button class="primary" :disabled="!enabled || !hasBindTarget || (form.cardType === 'COURSE' && (!form.targetId || coursesLoading || !!coursesError)) || (form.cardType === 'SECTION' && !form.targetId)" @click="createBatch">生成批次</button></div>

    <div v-if="generated" class="card generated">
      <h3>批次 #{{ generated.batchId }} 原始卡密（仅本次展示）</h3>
      <div class="bar">
        <button @click="downloadGenerated('txt')">下载 TXT</button>
        <button @click="downloadGenerated('csv')">下载 CSV</button>
        <button @click="copyGenerated">复制全部</button>
      </div>
      <textarea readonly :value="generated.cards.join('\n')" rows="6" />
    </div>

    <div class="list-head"><h3>历史批次</h3><button class="danger mini" @click="deleteAllBatches">一键删除全部批次</button></div>
    <table class="as-cards">
      <thead><tr><th>ID</th><th>名称</th><th>绑定用户</th><th>发卡时间</th><th>类型/额度</th><th>目标</th><th>总数/已兑/未兑/禁用</th><th>状态</th><th>有效期</th><th>创建</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="b in pagedBatches" :key="b.id">
          <td>#{{ b.id }}</td><td>{{ b.name }}</td><td><span v-if="b.boundAllUsers" class="soft-badge bound-all">全部用户（所有人可兑换）</span><template v-else>{{ b.boundAccount ? b.boundAccount + "（" + (b.boundUserName || "未设置姓名") + "）" : "未绑定（旧批次）" }}</template></td><td class="mono">{{ b.issuedAt || "-" }}</td>
          <td>{{ typeLabel(b.cardType) }} × {{ b.quotaAmount }}</td>
          <td>{{ b.targetLabel || secLabel(b.targetId) || b.targetId || "-" }}</td>
          <td>{{ b.totalCount }} / {{ b.redeemedCount }} / {{ b.unusedCount }} / {{ b.disabledCount }}</td>
          <td><span class="soft-badge" :class="'bs-' + String(b.status || '').toLowerCase()">{{ batchStatusLabel(b.status) }}</span></td>
          <td class="mono">{{ b.expiresAt || "长期" }}</td><td class="mono">{{ b.createdAt }}</td>
          <td class="ops"><button v-if="b.status === 'ACTIVE'" class="mini" @click="voidBatch(b)">作废未兑换</button><button class="danger mini" @click="deleteBatchRow(b)">删除</button></td>
        </tr>
        <tr v-if="!batches.length"><td colspan="11" class="hint">暂无卡密批次</td></tr>
      </tbody>
    </table>
    <PagerBar v-model:page="batchPage" :page-count="batchPages" :total="batches.length" />

    <div class="list-head"><h3>卡密查询 / 单张管理</h3><button class="danger mini" @click="deleteAllCards">一键删除全部卡密</button></div>
    <div class="bar wrap">
      <select v-model="cardFilter.batchId"><option value="">全部批次</option><option v-for="b in batches" :key="b.id" :value="b.id">#{{ b.id }} {{ b.name }}</option></select>
      <select v-model="cardFilter.status"><option value="">全部状态</option><option value="UNUSED">未兑换</option><option value="REDEEMED">已兑换（已失效）</option><option value="DISABLED">已禁用</option></select>
      <input v-model="cardFilter.code" placeholder="输入完整卡密精确查询" />
      <button @click="loadCards">查询</button>
    </div>
    <table class="as-cards">
      <thead><tr><th>卡密ID</th><th>批次</th><th>卡密（脱敏）</th><th>绑定用户</th><th>发卡时间</th><th>类型/额度</th><th>目标</th><th>状态</th><th>兑换人</th><th>兑换时间</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="c in pagedCards" :key="c.id">
          <td>#{{ c.id }}</td><td>#{{ c.batchId }} {{ c.batchName }}</td><td class="mono">{{ c.codeMask }}</td><td><span v-if="c.boundAllUsers" class="soft-badge bound-all">全部用户（所有人可兑换）</span><template v-else>{{ c.boundAccount ? c.boundAccount + "（" + (c.boundUserName || "未设置姓名") + "）" : "未绑定（旧卡）" }}</template></td><td class="mono">{{ c.issuedAt || "-" }}</td>
          <td>{{ typeLabel(c.cardType) }} × {{ c.quotaAmount }}</td><td>{{ c.targetLabel || secLabel(c.targetId) || c.targetId || "-" }}</td>
          <td><span class="soft-badge" :class="'cs-' + String(c.status || '').toLowerCase()">{{ cardStatusLabel(c.status) }}</span></td><td>{{ c.redeemedAccount || "-" }}</td><td class="mono">{{ c.redeemedAt || "-" }}</td>
          <td class="ops"><button v-if="c.status === 'UNUSED'" class="mini" @click="disableCard(c)">禁用</button><button class="danger mini" @click="deleteCardRow(c)">删除</button></td>
        </tr>
        <tr v-if="!cards.length"><td colspan="11" class="hint">没有匹配的卡密</td></tr>
      </tbody>
    </table>
    <PagerBar v-model:page="cardPage" :page-count="cardPages" :total="cards.length" />

    <h3>用户额度 / 兑换记录 / 流水 / 任务限制</h3>
    <div class="bar wrap">
      <select v-model.number="userId" @change="loadDetail">
        <option :value="null">选择用户</option>
        <option v-for="u in users" :key="u.id" :value="u.id">{{ u.account }}（{{ u.name || "未设置姓名" }}）</option>
      </select>
      <button v-if="userId" @click="loadDetail">刷新该用户</button>
      <span class="hint">注：「配额」旧字段是并发任务上限，不是课程额度；以下才是课程额度与启动限制。</span>
    </div>
    <template v-if="userId && detail.limits">
      <div class="card">
        <h4>任务使用限制（立即生效；历史真实启动记录保留并按新窗口重新统计）</h4>
        <div class="form-grid">
          <label>统计时间窗口（小时）<input v-model.number="limits.windowHours" type="number" min="1" /></label>
          <label>窗口内最大启动次数（0=不限制）<input v-model.number="limits.maxLaunches" type="number" min="0" /></label>
          <label>单次最大课程数（0=不限制）<input v-model.number="limits.maxCourses" type="number" min="0" /></label>
        </div>
        <div class="bar"><span class="hint">窗口内已确认 {{ detail.launches?.confirmedCount }} 次，排队预占 {{ detail.launches?.reservedCount }} 次，剩余 {{ detail.launches?.remaining < 0 ? "不限" : detail.launches?.remaining }}</span><button class="primary" @click="saveLimits">保存限制</button></div>
      </div>

      <table class="as-cards">
        <thead><tr><th>授权ID</th><th>类型</th><th>目标</th><th>总额</th><th>已消耗</th><th>已预占</th><th>可用</th><th>来源卡密</th><th>创建</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="g in pagedGrants" :key="g.id">
            <td>#{{ g.id }}</td><td>{{ typeLabel(g.quotaType) }}</td><td>{{ g.targetLabel || secLabel(g.targetId) || g.targetId || "-" }}</td>
            <td>{{ g.totalQuota }}</td><td>{{ g.usedQuota }}</td><td>{{ g.reservedQuota }}</td><td><strong>{{ g.availableQuota }}</strong></td><td>{{ g.sourceCardId || "管理员调整" }}</td><td class="mono">{{ g.createdAt }}</td><td><button class="danger mini" @click="deleteGrantRow(g)">删除</button></td>
          </tr>
          <tr v-if="!detail.grants.length"><td colspan="10" class="hint">该用户暂无课程额度（卡密系统关闭且无额度时保持老用户兼容，不强制扣额度）</td></tr>
        </tbody>
      </table>
      <PagerBar v-model:page="grantPage" :page-count="grantPages" :total="grantsList.length" />

      <div class="card">
        <h4>管理员手动调整额度（全部必须填写原因并记流水）</h4>
        <h5>增加额度</h5>
        <div class="form-grid">
          <label>额度类型
            <select v-model="grantForm.quotaType" @change="onGrantTypeChange">
              <option value="GENERAL">通用额度（任意课程/板块）</option>
              <option value="COURSE">指定课程额度</option>
              <option value="SECTION">板块额度（细分视频/文档/章节测验/作业）</option>
            </select>
          </label>
          <label v-if="grantForm.quotaType === 'COURSE'">选择具体课程（来自该用户学习通课程列表）
            <select v-model="grantForm.targetId" @change="onGrantCoursePick" :disabled="grantCoursesLoading || !!grantCoursesError || !grantCourses.length">
              <option value="">{{ grantCoursesLoading ? "正在读取该用户课程…" : (grantCoursesError ? "读取课程失败" : (!grantCourses.length ? "该用户课程列表为空" : "请选择具体课程")) }}</option>
              <option v-for="c in grantCourses" :key="c.key" :value="c.key">{{ c.title }}（{{ c.key }}）</option>
            </select>
            <span v-if="grantCoursesError" class="hint err-text">{{ grantCoursesError }}，请让该用户重新登录后再试。<button type="button" class="mini retry" @click="loadGrantCourses">重新读取课程</button></span>
            <span v-else-if="grantForm.targetId" class="hint">已选课程：{{ grantForm.targetLabel }}（key: {{ grantForm.targetId }}）</span>
          </label>
          <label v-if="grantForm.quotaType === 'SECTION'">选择板块额度细分
            <select v-model="grantForm.targetId" @change="onGrantSectionPick">
              <option value="">请选择板块额度</option>
              <option v-for="s in SECTIONS" :key="s.v" :value="s.v">{{ s.l }}额度</option>
            </select>
          </label>
          <label>数量（门数）<input v-model.number="grantForm.amount" type="number" min="1" /></label>
          <label>原因（必填）<input v-model="grantForm.reason" placeholder="必填，将记录到额度流水" /></label>
        </div>
        <div class="bar"><span class="hint" v-if="grantForm.targetLabel">适用范围：{{ grantForm.targetLabel }}</span><button class="primary" @click="adminGrant">增加授权</button></div>
        <h5>扣减额度</h5>
        <div class="form-grid">
          <label>选择要扣减的额度授权
            <select v-model="deductForm.grantId" :disabled="!detail.grants?.length">
              <option value="">{{ detail.grants?.length ? "请选择额度授权" : "该用户暂无可用额度授权" }}</option>
              <option v-for="g in detail.grants" :key="g.id" :value="String(g.id)">{{ typeLabel(g.quotaType) }} · {{ g.targetLabel || secLabel(g.targetId) || "全部课程/板块" }} · 可用 {{ g.availableQuota }} 门</option>
            </select>
          </label>
          <label>扣减数量（门数）<input v-model.number="deductForm.amount" type="number" min="1" /></label>
          <label>原因（必填）<input v-model="deductForm.reason" placeholder="必填，将记录到额度流水" /></label>
        </div>
        <div class="bar"><button class="danger" @click="adminDeduct">扣减可用额度</button></div>
        <h5>退款 / 返还额度</h5>
        <div class="form-grid">
          <label>选择要退款的额度授权（仅显示已消耗）
            <select v-model="refundForm.grantId" @change="onRefundGrantChange" :disabled="!refundableGrants.length">
              <option value="">{{ refundableGrants.length ? "请选择已消耗的额度授权" : "该用户暂无已消耗的额度授权可退款" }}</option>
              <option v-for="g in refundableGrants" :key="g.id" :value="String(g.id)">{{ typeLabel(g.quotaType) }} · {{ g.targetLabel || secLabel(g.targetId) || "全部课程/板块" }} · 已消耗 {{ g.usedQuota }} / 总 {{ g.totalQuota }} 门</option>
            </select>
          </label>
          <label>关联任务（可选，动态来自真实消费明细）
            <select v-model="refundForm.taskId" :disabled="!refundTaskOptions.length">
              <option value="">{{ refundTaskOptions.length ? "不关联任务（仅按授权退款）" : "该授权暂无关联消费任务" }}</option>
              <option v-for="t in refundTaskOptions" :key="t.taskId" :value="String(t.taskId)">任务 #{{ t.taskId }}</option>
            </select>
          </label>
          <label>退款数量（门数）<input v-model.number="refundForm.amount" type="number" min="1" /></label>
          <label>原因（必填）<input v-model="refundForm.reason" placeholder="必填，将记录到独立退款流水" /></label>
        </div>
        <div class="bar"><button @click="adminRefund">退款 / 返还（独立流水）</button></div>
      </div>

      <h4>额度流水（最近 200 条）</h4>
      <table class="as-cards">
        <thead><tr><th>时间</th><th>操作</th><th>授权</th><th>任务/执行</th><th>变化</th><th>操作前→后可用</th><th>原因</th><th>管理员</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="l in pagedLedger" :key="l.id">
            <td class="mono">{{ l.createdAt }}</td><td><span class="op-badge" :class="'op-' + String(l.opType || '').toLowerCase()">{{ opLabel(l.opType) }}</span></td><td>#{{ l.grantId }} {{ l.quotaType ? typeLabel(l.quotaType) : "" }} {{ secLabel(l.targetId) || l.targetId || "" }}</td>
            <td class="mono">{{ l.taskId ? `#${l.taskId} / ${l.executionId || "-"}` : "-" }}</td>
            <td :class="l.delta < 0 ? 'neg' : (l.delta > 0 ? 'pos' : '')">{{ l.delta > 0 ? "+" : "" }}{{ l.delta }}</td>
            <td>{{ l.beforeBalance }} → {{ l.afterBalance }}</td><td>{{ l.reason }}</td><td>{{ l.adminId || "-" }}</td><td><button class="danger mini" @click="hideLedgerRow(l)">删除</button></td>
          </tr>
          <tr v-if="!detail.ledger?.length"><td colspan="9" class="hint">暂无流水</td></tr>
        </tbody>
      </table>
      <PagerBar v-model:page="ledgerPage" :page-count="ledgerPages" :total="ledgerList.length" />
      <h4>最近启动记录</h4>
      <table class="as-cards">
        <thead><tr><th>任务ID</th><th>executionId</th><th>状态</th><th>预占时间</th><th>确认时间</th><th>释放时间</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="l in pagedLaunches" :key="l.executionId + l.taskId">
            <td>#{{ l.taskId }}</td><td class="mono">{{ l.executionId }}</td><td><span class="soft-badge" :class="'ls-' + String(l.status || '').toLowerCase()">{{ launchStatusLabel(l.status) }}</span></td><td class="mono">{{ l.reservedAt }}</td><td class="mono">{{ l.confirmedAt || "-" }}</td><td class="mono">{{ l.releasedAt || "-" }}</td><td><button class="danger mini" @click="deleteLaunchRow(l)">删除</button></td>
          </tr>
          <tr v-if="!detail.recentLaunches?.length"><td colspan="7" class="hint">暂无启动记录</td></tr>
        </tbody>
      </table>
      <PagerBar v-model:page="launchPage" :page-count="launchPages" :total="launchList.length" />
    </template>
  </section>
</template>

<style scoped>
.qa { max-width: 1180px; }
.qa h3 { margin: 20px 0 10px; color: #dfe9ff; font-size: 16px; }
.list-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.list-head h3 { margin: 20px 0 10px; }
.qa h4 { margin: 10px 0 8px; color: #b7c6dd; font-size: 13px; }
.qa h5 { margin: 14px 0 4px; color: #cfe0ff; font-size: 12.5px; font-weight: 600; }
.qa h5:first-of-type { margin-top: 8px; }
.card { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 14px 16px; margin: 10px 0; }
.switch-card { display: flex; align-items: center; justify-content: space-between; gap: 18px; flex-wrap: wrap; }
.switch-card h3 { margin: 0 0 6px; }
.switch-side { display: flex; align-items: center; gap: 10px; }
.pill { display: inline-flex; padding: 3px 10px; border-radius: 99px; font-size: 12px; border: 1px solid transparent; }
.pill.on { color: #6fe3a1; background: rgba(70,192,122,.12); border-color: rgba(70,192,122,.3); }
.pill.off { color: #ffd166; background: rgba(255,209,102,.1); border-color: rgba(255,209,102,.28); }
.form-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 10px 14px; margin: 10px 0; }
.form-grid .wide { grid-column: 1 / -1; }
.form-grid label { display: flex; flex-direction: column; gap: 5px; font-size: 12px; color: #93a3ba; }
.form-grid input, .form-grid select, .bar input, .bar select { width: 100%; box-sizing: border-box; }
.bar { display: flex; align-items: center; justify-content: flex-end; gap: 8px; margin: 10px 0; flex-wrap: wrap; }
.bar.wrap { justify-content: flex-start; flex-wrap: wrap; }
.bar.wrap input, .bar.wrap select { width: auto; min-width: 150px; }
.generated textarea { width: 100%; box-sizing: border-box; margin-top: 8px; font-family: ui-monospace, Consolas, monospace; font-size: 12px; background: #0a1018; color: #cfe3ff; border: 1px solid #223044; border-radius: 8px; padding: 10px; }
.hint { color: #7f8b9e; font-size: 12px; line-height: 1.6; }
.hint.err-text { color: #ffb4bd; }
.retry { margin-left: 6px; padding: 3px 8px; font-size: 11px; min-height: 0; }
.subpick { display: flex; flex-direction: column; gap: 8px; }
.subpick-title { font-size: 12px; color: #93a3ba; }
.section-pick { display: flex; gap: 8px; flex-wrap: wrap; }
.sec-opt { display: flex; flex-direction: column; align-items: flex-start; gap: 2px; min-width: 128px; padding: 9px 14px; border-radius: 10px; border: 1px solid #2a3a52; background: #101824; color: #bfd0e8; font-size: 13px; }
.sec-opt small { font-size: 10.5px; color: #74869d; font-weight: 400; }
.sec-opt:hover { border-color: #4a6b9c; background: #162235; }
.sec-opt.active { border-color: #6f8cff; background: #1a2a52; color: #eef4ff; box-shadow: inset 0 0 0 1px rgba(111,140,255,.35); }
.sec-opt.active small { color: #a9bdff; }
.quota-kind-note { padding: 9px 12px; border-radius: 10px; border: 1px dashed #2a3a52; color: #93a3ba; font-size: 12.5px; }
.quota-kind-note strong { color: #cfe0ff; }
.err { color: #ffb4bd; } .ok { color: #7fd18b; }
.neg { color: #ff9a9a; } .pos { color: #7fd18b; }
.ops { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
.soft-badge, .op-badge { display: inline-flex; align-items: center; padding: 2px 9px; border-radius: 99px; font-size: 11.5px; font-weight: 500; line-height: 1.55; border: 1px solid transparent; white-space: nowrap; }
/* 批次状态 */
.bs-active { color: #6fe3a1; background: rgba(70,192,122,.13); border-color: rgba(70,192,122,.32); }
.bs-voided { color: #ff9a9a; background: rgba(255,92,108,.11); border-color: rgba(255,92,108,.3); }
.soft-badge.bound-all { color: #c7b3ff; background: rgba(169,139,255,.12); border-color: rgba(169,139,255,.32); }
/* 卡密状态 */
.cs-unused { color: #8fb4ff; background: rgba(106,168,255,.12); border-color: rgba(106,168,255,.32); }
.cs-redeemed { color: #6fe3a1; background: rgba(70,192,122,.13); border-color: rgba(70,192,122,.32); }
.cs-disabled { color: #ff9a9a; background: rgba(255,92,108,.11); border-color: rgba(255,92,108,.3); }
/* 启动记录状态 */
.ls-reserved { color: #ffd166; background: rgba(255,209,102,.11); border-color: rgba(255,209,102,.3); }
.ls-confirmed { color: #6fe3a1; background: rgba(70,192,122,.13); border-color: rgba(70,192,122,.32); }
.ls-released { color: #9aa8ba; background: rgba(154,168,186,.1); border-color: rgba(154,168,186,.28); }
/* 额度流水操作类型 */
.op-grant, .op-refund, .op-admin_grant { color: #6fe3a1; background: rgba(70,192,122,.12); border-color: rgba(70,192,122,.3); }
.op-reserve { color: #ffd166; background: rgba(255,209,102,.11); border-color: rgba(255,209,102,.3); }
.op-consume { color: #8fb4ff; background: rgba(106,168,255,.12); border-color: rgba(106,168,255,.32); }
.op-release { color: #9aa8ba; background: rgba(154,168,186,.1); border-color: rgba(154,168,186,.28); }
.op-admin_deduct { color: #ff9a9a; background: rgba(255,92,108,.11); border-color: rgba(255,92,108,.3); }
.as-cards td, .as-cards th { vertical-align: middle; }
</style>
