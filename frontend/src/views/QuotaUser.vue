<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { api } from "../api";
import PagerBar from "../components/PagerBar.vue";

const data = ref<any>({ grants: [], limits: {}, launches: {}, redemptions: [], ledger: [], enabled: false });
const code = ref("");
const busy = ref(false); const msg = ref(""); const error = ref("");
const lastResult = ref<any>(null);

// 所有列表统一分页（每页 8 条）
const PAGE_SIZE = 8;
const grantsList = computed<any[]>(() => data.value.grants || []);
const redemptionsList = computed<any[]>(() => data.value.redemptions || []);
const ledgerList = computed<any[]>(() => data.value.ledger || []);
const grantPage = ref(1); const grantPages = computed(() => Math.max(1, Math.ceil(grantsList.value.length / PAGE_SIZE)));
const pagedGrants = computed(() => grantsList.value.slice((grantPage.value - 1) * PAGE_SIZE, grantPage.value * PAGE_SIZE));
const redeemPage = ref(1); const redeemPages = computed(() => Math.max(1, Math.ceil(redemptionsList.value.length / PAGE_SIZE)));
const pagedRedemptions = computed(() => redemptionsList.value.slice((redeemPage.value - 1) * PAGE_SIZE, redeemPage.value * PAGE_SIZE));
const ledgerPage = ref(1); const ledgerPages = computed(() => Math.max(1, Math.ceil(ledgerList.value.length / PAGE_SIZE)));
const pagedLedger = computed(() => ledgerList.value.slice((ledgerPage.value - 1) * PAGE_SIZE, ledgerPage.value * PAGE_SIZE));
watch(grantPages, (n) => { if (grantPage.value > n) grantPage.value = n; });
watch(redeemPages, (n) => { if (redeemPage.value > n) redeemPage.value = n; });
watch(ledgerPages, (n) => { if (ledgerPage.value > n) ledgerPage.value = n; });

async function load() {
  try {
    data.value = await api.quotaMe();
    grantPage.value = 1; redeemPage.value = 1; ledgerPage.value = 1;
  } catch (e: any) { error.value = e.message; }
}
async function redeem() {
  if (!code.value.trim()) { error.value = "请输入卡密"; return; }
  error.value = ""; msg.value = ""; lastResult.value = null; busy.value = true;
  try {
    const r = await api.redeemCard(code.value.trim());
    lastResult.value = r; msg.value = `兑换成功：获得 ${typeLabel(r.quotaType)} 额度 ${r.quotaAmount} 门${r.targetLabel || r.targetId ? "（" + (r.targetLabel || r.targetId) + "）" : ""}`;
    code.value = ""; await load();
  } catch (e: any) { error.value = e.message || "兑换失败"; } finally { busy.value = false; }
}
async function hideRedemption(r: any) {
  if (!confirm("从我的卡密兑换列表删除这条记录？（仅隐藏你的显示，卡密与额度记录管理员端仍保留审计）")) return;
  error.value = ""; msg.value = "";
  try { await api.quotaHideRedemption(r.cardId || r.id); msg.value = "已从我的兑换列表删除该记录"; await load(); }
  catch (e: any) { error.value = e.message; }
}
async function hideLedger(l: any) {
  if (!confirm("从我的额度流水列表删除这条记录？（仅隐藏你的显示，管理员端与数据库仍保留审计）")) return;
  error.value = ""; msg.value = "";
  try { await api.quotaHideLedger(l.id); msg.value = "已从我的流水列表删除该记录"; await load(); }
  catch (e: any) { error.value = e.message; }
}
function typeLabel(t: string) { return t === "GENERAL" ? "通用课程额度" : t === "COURSE" ? "指定课程额度" : "指定板块额度"; }
const OP_LABELS: Record<string, string> = {
  GRANT: "卡密兑换发放", RESERVE: "任务预占", CONSUME: "任务正式扣除", RELEASE: "释放预占",
  REFUND: "退款返还", ADMIN_GRANT: "管理员增加额度", ADMIN_DEDUCT: "管理员扣减额度"
};
function opLabel(s: string) { return OP_LABELS[s] || s || "未知操作"; }
function targetLabel(g: any) {
  if (!g.targetId && !g.targetLabel) return "任意课程/任意板块";
  if (g.targetLabel) return g.targetLabel;
  const map: any = { video: "视频任务", document: "文档任务", quiz: "章节测验", homework: "作业任务" };
  return map[g.targetId] || g.targetId;
}
const general = computed(() => (data.value.grants || []).filter((g: any) => g.quotaType === "GENERAL"));
const courses = computed(() => (data.value.grants || []).filter((g: any) => g.quotaType === "COURSE"));
const sections = computed(() => (data.value.grants || []).filter((g: any) => g.quotaType === "SECTION"));
const sumAvail = (arr: any[]) => arr.reduce((s, g) => s + (g.availableQuota || 0), 0);
const generalAvail = computed(() => sumAvail(general.value));
const launches = computed(() => data.value.launches || {});
const limits = computed(() => data.value.limits || {});
onMounted(load);
</script>

<template>
  <section class="qu">
    <h2>我的额度与卡密兑换</h2>
    <div class="qu-summary">
      <div class="qbox"><div class="qk">通用课程额度</div><div class="qv">{{ generalAvail }} <small>门</small></div></div>
      <div class="qbox"><div class="qk">最近 {{ launches.windowHours || 24 }} 小时任务启动</div><div class="qv">{{ launches.confirmedCount || 0 }} <small>次已确认</small><span v-if="launches.reservedCount" class="dim"> · {{ launches.reservedCount }} 个预占中</span></div><div class="qs">上限 {{ launches.maxLaunches > 0 ? launches.maxLaunches : "不限" }} · 剩余 {{ launches.remaining < 0 ? "不限" : launches.remaining }}</div></div>
      <div class="qbox"><div class="qk">单次最多可选课程</div><div class="qv">{{ limits.maxCourses > 0 ? limits.maxCourses : "不限" }} <small>门</small></div><div class="qs">同时运行上限仍由旧「配额」字段控制</div></div>
    </div>

    <div class="qu-redeem card">
      <h3>兑换卡密</h3>
      <div v-if="data.enabled">
        <p class="hint">输入管理员签发的卡密，兑换后额度立即进入你的账户；同一张卡密只能成功兑换一次。</p>
        <div class="row">
          <input v-model="code" placeholder="SST-XXXX-XXXX-XXXX-XXXX-XXXX" @keyup.enter="redeem" :disabled="busy" />
          <button class="primary" :disabled="busy || !code.trim()" @click="redeem">{{ busy ? "兑换中…" : "立即兑换" }}</button>
        </div>
        <p v-if="msg" class="ok">{{ msg }}</p>
        <p v-if="error" class="err">{{ error }}</p>
      </div>
      <p v-else class="hint">卡密系统当前未启用，暂不能兑换卡密；关闭期间所有用户启动任务暂停额度校验与扣除，你已有的额度会保留，管理员重新开启后继续生效。</p>
    </div>

    <h3>我的额度明细</h3>
    <table class="as-cards">
      <thead><tr><th>类型</th><th>适用范围</th><th>总额度</th><th>已消耗</th><th>预占中</th><th>可用额度</th><th>获得时间</th></tr></thead>
      <tbody>
        <tr v-for="g in pagedGrants" :key="g.id">
          <td><span class="kind-badge" :class="'kind-' + String(g.quotaType || '').toLowerCase()">{{ typeLabel(g.quotaType) }}</span></td><td>{{ targetLabel(g) }}</td><td>{{ g.totalQuota }} 门</td><td>{{ g.usedQuota }} 门</td><td>{{ g.reservedQuota }} 门</td><td><strong>{{ g.availableQuota }} 门</strong></td><td class="mono">{{ g.createdAt }}</td>
        </tr>
        <tr v-if="!data.grants?.length"><td colspan="7" class="hint">暂无课程额度。{{ data.enabled ? "兑换卡密后即可获得额度。" : "卡密系统关闭期间不校验课程额度，可直接按原有方式创建任务。" }}</td></tr>
      </tbody>
    </table>
    <PagerBar v-model:page="grantPage" :page-count="grantPages" :total="grantsList.length" />
    <div v-if="courses.length || sections.length" class="hint scope-note">
      指定课程额度：{{ courses.length ? courses.map(g => `${targetLabel(g)} 可用 ${g.availableQuota} 门`).join("；") : "无" }}；
      指定板块额度：{{ sections.length ? sections.map(g => `${targetLabel(g)} 可用 ${g.availableQuota} 门`).join("；") : "无" }}。
      每次启动按「指定板块 → 指定课程 → 通用」整案选择，不会跨类型混扣。
    </div>

    <h3>我的卡密兑换列表</h3>
    <table class="as-cards">
      <thead><tr><th>卡密ID</th><th>卡密额度</th><th>卡密类型</th><th>适用范围</th><th>兑换时间</th><th>卡密（脱敏）</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="r in pagedRedemptions" :key="r.cardId || r.id">
          <td class="mono">#{{ r.cardId || r.id }}</td>
          <td><strong>+{{ r.cardQuota ?? r.quotaAmount }} 门</strong></td>
          <td><span class="kind-badge" :class="'kind-' + String(r.cardType || '').toLowerCase()">{{ typeLabel(r.cardType) }}</span></td>
          <td>{{ r.targetLabel || r.targetId || "通用（不限课程与板块）" }}</td>
          <td class="mono">{{ r.redeemTime || r.redeemedAt }}</td>
          <td class="mono">{{ r.codeMask }}</td>
          <td><button type="button" class="danger mini" @click="hideRedemption(r)">删除</button></td>
        </tr>
        <tr v-if="!data.redemptions?.length"><td colspan="7" class="hint">暂无卡密兑换记录</td></tr>
      </tbody>
    </table>
    <PagerBar v-model:page="redeemPage" :page-count="redeemPages" :total="redemptionsList.length" />

    <h3>我的额度流水（最近 50 条）</h3>
    <table class="as-cards">
      <thead><tr><th>时间</th><th>操作</th><th>变化</th><th>操作前→后可用</th><th>说明</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="l in pagedLedger" :key="l.id"><td class="mono">{{ l.createdAt }}</td><td><span class="op-badge" :class="'op-' + String(l.opType || '').toLowerCase()">{{ opLabel(l.opType) }}</span></td><td :class="l.delta > 0 ? 'pos' : (l.delta < 0 ? 'neg' : 'zero')">{{ l.delta > 0 ? "+" : "" }}{{ l.delta }} 门</td><td>{{ l.beforeBalance }} → {{ l.afterBalance }}</td><td>{{ l.reason }}</td><td><button type="button" class="danger mini" @click="hideLedger(l)">删除</button></td></tr>
        <tr v-if="!data.ledger?.length"><td colspan="6" class="hint">暂无流水</td></tr>
      </tbody>
    </table>
    <PagerBar v-model:page="ledgerPage" :page-count="ledgerPages" :total="ledgerList.length" />
  </section>
</template>

<style scoped>
.qu { margin-bottom: 22px; }
.qu-summary { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin: 10px 0 14px; }
.qbox { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 13px 15px; }
.qk { font-size: 12px; color: #8c9bb0; }
.qv { font-size: 24px; font-weight: 700; color: #eef4ff; margin-top: 4px; }
.qv small { font-size: 12px; font-weight: 400; color: #9fb0c8; }
.qv .dim { font-size: 12px; font-weight: 400; color: #ffd166; }
.qs { font-size: 11px; color: #77879e; margin-top: 4px; }
.card { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 14px 16px; }
.qu-redeem h3 { margin: 0 0 6px; font-size: 15px; color: #dfe9ff; }
.row { display: flex; gap: 10px; flex-wrap: wrap; }
.row input { flex: 1 1 280px; min-width: 0; }
.hint { color: #7f8b9e; font-size: 12px; line-height: 1.65; }
.ok { color: #7fd18b; font-size: 13px; } .err { color: #ffb4bd; font-size: 13px; }
.scope-note { margin: 8px 0 4px; }
.qu h3 { margin: 16px 0 8px; font-size: 15px; color: #dfe9ff; }
.kind-badge, .op-badge { display: inline-flex; align-items: center; padding: 2px 9px; border-radius: 99px; font-size: 11.5px; font-weight: 500; line-height: 1.55; border: 1px solid transparent; white-space: nowrap; }
.kind-general { color: #8fb4ff; background: rgba(106,168,255,.12); border-color: rgba(106,168,255,.32); }
.kind-course { color: #6fe3a1; background: rgba(70,192,122,.12); border-color: rgba(70,192,122,.3); }
.kind-section { color: #ffc78b; background: rgba(255,184,107,.11); border-color: rgba(255,184,107,.3); }
.op-grant, .op-refund, .op-admin_grant { color: #6fe3a1; background: rgba(70,192,122,.12); border-color: rgba(70,192,122,.3); }
.op-reserve { color: #ffd166; background: rgba(255,209,102,.11); border-color: rgba(255,209,102,.3); }
.op-consume { color: #8fb4ff; background: rgba(106,168,255,.12); border-color: rgba(106,168,255,.32); }
.op-release { color: #9aa8ba; background: rgba(154,168,186,.1); border-color: rgba(154,168,186,.28); }
.op-admin_deduct { color: #ff9a9a; background: rgba(255,92,108,.11); border-color: rgba(255,92,108,.3); }
.pos { color: #7fd18b; font-weight: 600; } .neg { color: #ff9a9a; font-weight: 600; } .zero { color: #93a3ba; }
@media (max-width: 720px) { .qu-summary { grid-template-columns: 1fr; } }
</style>
