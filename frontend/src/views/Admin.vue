<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { api } from "../api";
import { statusClass, statusText } from "../status";
import TaskDetail from "./TaskDetail.vue";
import ProxyPanel from "../components/ProxyPanel.vue";
import QuotaAdmin from "./QuotaAdmin.vue";
import ContactAdmin from "./ContactAdmin.vue";
import { connectAdmin, type WsState } from "../ws";

const users = ref<any[]>([]);
const tasks = ref<any[]>([]);
const queue = ref<any[]>([]);
const conc = ref<{ poolSize: number; running: number }>({ poolSize: 2, running: 0 });
const error = ref("");
const ok = ref("");
const cfgOpen = ref(false);
const cfgUser = ref<any>(null);
const cfgJson = ref("");
// ---- 查看学生额度弹窗 ----
const quotaOpen = ref(false);
const quotaUser = ref<any>(null);
const quotaData = ref<any>(null);
const quotaLoading = ref(false);
const quotaError = ref("");
async function showQuota(u: any) {
  quotaUser.value = u;
  quotaOpen.value = true;
  quotaData.value = null;
  quotaError.value = "";
  quotaLoading.value = true;
  try { quotaData.value = await api.adminUserQuota(u.id); }
  catch (e: any) { quotaError.value = e.message || "读取额度失败"; }
  finally { quotaLoading.value = false; }
}
function quotaTypeLabel(t: string) {
  return t === "GENERAL" ? "通用额度" : t === "COURSE" ? "指定课程额度" : t === "SECTION" ? "板块额度" : (t || "-");
}
function quotaTargetLabel(g: any) {
  if (g.targetLabel) return g.targetLabel;
  const sec: Record<string, string> = { video: "视频额度", document: "文档额度", quiz: "章节测验额度", homework: "作业额度" };
  return sec[g.targetId] || g.targetId || "全部课程/板块";
}
function sumQuota(type: string) {
  return (quotaData.value?.grants || []).filter((g: any) => g.quotaType === type)
    .reduce((s: number, g: any) => s + Number(g.availableQuota || 0), 0);
}
const page = ref(1);
const adminTab = ref<"main" | "quota" | "settings">("main");
const health = ref<any>(null);
async function loadHealth() {
  try { health.value = await api.adminHealth(); } catch { /* 健康面板失败不影响主功能 */ }
}

// ---- 用户列表：搜索 + 分页 ----
const userKeyword = ref("");
const userPage = ref(1);
const USER_PAGE = 10;

const filteredUsers = computed(() => {
  const k = userKeyword.value.trim().toLowerCase();
  if (!k) return users.value;
  return users.value.filter((u: any) =>
    String(u.name || "").toLowerCase().includes(k) ||
    String(u.account || "").toLowerCase().includes(k) ||
    String(u.aiModel || "").toLowerCase().includes(k) ||
    String(u.banFlags || "").toLowerCase().includes(k)
  );
});
const userPageCount = computed(() => Math.max(1, Math.ceil(filteredUsers.value.length / USER_PAGE)));
const pagedUsers = computed(() =>
  filteredUsers.value.slice((userPage.value - 1) * USER_PAGE, userPage.value * USER_PAGE));

function resetUserPage() { userPage.value = 1; }
const detailId = ref<number | null>(null);

// ---- 代学生开任务 ----
const proxyUserId = ref<number | null>(null);
const proxyCourses = ref<any[]>([]);
const proxyPicked = ref<string[]>([]);
const proxyBusy = ref(false);
const proxyMsg = ref("");
const proxyFlags = ref({ video: true, document: true, quiz: false, homework: false });
const proxyUser = computed(() => users.value.find((u) => u.id === proxyUserId.value) || null);
const proxyAiReady = computed(() => !!proxyUser.value?.aiConfigured);
const progressMap = ref<Record<string, any>>({});
const progressBusy = ref("");
const scanState = ref("");        // 例：扫描中 12/46
const scanning = ref(false);

/** 判断这门课是否还有未完成任务点。 */
function hasTodo(r: any): boolean {
  if (!r || !r.ok) return false;
  const left = (arr: any[]) => (arr && arr[1] > 0 ? arr[1] : 0);
  return left(r.video) + left(r.document) + left(r.audio) + left(r.other) > 0;
}

/** 逐门扫描，扫完把"还有任务"的课自动勾上。 */
async function scanAll() {
  if (!proxyUserId.value) { proxyMsg.value = "先选一个用户"; return; }
  if (!proxyCourses.value.length) { proxyMsg.value = "先读取他的课程"; return; }
  scanning.value = true;
  proxyPicked.value = [];
  const total = proxyCourses.value.length;
  let done = 0;
  for (const c of proxyCourses.value) {
    done++;
    scanState.value = `扫描中 ${done}/${total}`;
    try {
      const r = await api.adminProgress(proxyUserId.value, c.key);
      progressMap.value[c.key] = r;
      if (hasTodo(r)) proxyPicked.value.push(c.key);
    } catch (e: any) {
      progressMap.value[c.key] = { ok: false, error: e.message };
    }
  }
  scanning.value = false;
  scanState.value = "";
  proxyMsg.value = `扫描完成：${proxyPicked.value.length}/${total} 门还有任务，已自动勾选`;
}

async function checkProgress(c: any) {
  if (!proxyUserId.value) return;
  progressBusy.value = c.key;
  try {
    const r = await api.adminProgress(proxyUserId.value, c.key);
    progressMap.value[c.key] = r;
  } catch (e: any) {
    progressMap.value[c.key] = { ok: false, error: e.message };
  } finally {
    progressBusy.value = "";
  }
}

function ago(ts: number): string {
  if (!ts) return "";
  const sec = Math.floor((Date.now() - ts) / 1000);
  if (sec < 60) return "刚刚扫描";
  if (sec < 3600) return `${Math.floor(sec / 60)} 分钟前扫描`;
  if (sec < 86400) return `${Math.floor(sec / 3600)} 小时前扫描`;
  return `${Math.floor(sec / 86400)} 天前扫描`;
}

function prog(c: any): string {
  const r = progressMap.value[c.key];
  if (!r) return "";
  if (!r.ok) return r.error || "读取失败";
  const parts: string[] = [];
  const add = (label: string, arr: any[]) => {
    if (!arr || !arr[0]) return;
    parts.push(`${label} ${arr[0] - arr[1]}/${arr[0]}`);
  };
  add("视频", r.video); add("文档", r.document); add("音频", r.audio); add("其他", r.other);
  const when = ago(r.scannedAt);
  const body = parts.length ? "未完成： " + parts.join(" · ") : "已全部完成";
  return when ? `${body}（${when}）` : body;
}
const wsState = ref<WsState>("connecting");
const wsTicks = ref(0);
const wsLast = ref("");
const PAGE = 15;

const MODULES = [
  { key: "video", label: "视频" },
  { key: "document", label: "文档" },
  { key: "quiz", label: "章节测验" },
  { key: "homework", label: "作业" }
];

const pageCount = computed(() => Math.max(1, Math.ceil(tasks.value.length / PAGE)));
const pagedTasks = computed(() => tasks.value.slice((page.value - 1) * PAGE, page.value * PAGE));

async function refresh() {
  error.value = "";
  try {
    users.value = await api.adminUsers();
    tasks.value = await api.adminTasks();
    queue.value = await api.adminQueue();
    conc.value = await api.adminConcurrency();
  } catch (e: any) {
    error.value = "没有管理员权限：" + e.message;
  }
}

function banList(u: any): string[] {
  return (u.banFlags || "").split(",").filter((x: string) => x);
}

async function saveQuota(u: any) {
  try { await api.setQuota(u.id, Number(u.quota)); ok.value = `已保存 #${u.id} 配额`; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function toggleBanned(u: any) {
  try {
    await api.setBanned(u.id, !!u.banned);
    ok.value = u.banned ? `已封禁 ${u.account}` : `已解封 ${u.account}`;
    await refresh();
  } catch (e: any) { error.value = e.message; }
}

async function toggleModule(u: any, mod: string) {
  const cur = banList(u);
  const next = cur.includes(mod) ? cur.filter((x) => x !== mod) : [...cur, mod];
  try { await api.setBans(u.id, next); ok.value = `已更新 ${u.account} 的板块权限`; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function loadProxyCourses() {
  if (!proxyUserId.value) { proxyMsg.value = "先选一个用户"; return; }
  proxyBusy.value = true;
  proxyMsg.value = "读取课程中…";
  proxyPicked.value = [];
  try {
    proxyCourses.value = await api.adminUserCourses(proxyUserId.value);
    proxyMsg.value = `读到 ${proxyCourses.value.length} 门课`;
  } catch (e: any) {
    proxyMsg.value = "读取失败：" + e.message;
    proxyCourses.value = [];
  } finally {
    proxyBusy.value = false;
  }
}

function toggleProxyCourse(key: string) {
  const i = proxyPicked.value.indexOf(key);
  if (i >= 0) proxyPicked.value.splice(i, 1);
  else proxyPicked.value.push(key);
}

async function startForUser() {
  if (!proxyUserId.value) { proxyMsg.value = "先选一个用户"; return; }
  if (!proxyPicked.value.length) { proxyMsg.value = "至少选一门课"; return; }
  const f = proxyFlags.value;
  if (!f.video && !f.document && !f.quiz && !f.homework) { proxyMsg.value = "至少选一个板块"; return; }
  proxyBusy.value = true;
  proxyMsg.value = "创建中…";
  try {
    const t = await api.adminCreateForUser(proxyUserId.value, {
      courseIds: proxyPicked.value,
      do_video: f.video,
      do_document: f.document,
      do_quiz: f.quiz,
      do_homework: f.homework
    });
    proxyMsg.value = `已创建任务 #${t.id}（用户：${proxyUser.value?.name || ""}）`;
    await refresh();
  } catch (e: any) {
    proxyMsg.value = e.message;
  } finally {
    proxyBusy.value = false;
  }
}

async function showConfig(u: any) {
  cfgUser.value = u;
  cfgOpen.value = true;
  cfgJson.value = "加载中…";
  try {
    const r = await api.adminUserConfig(u.id);
    cfgJson.value = JSON.stringify(r.config?.ai ?? {}, null, 2);
  } catch (e: any) { cfgJson.value = e.message; }
}

async function saveConcurrency() {
  try { await api.setConcurrency(Number(conc.value.poolSize)); ok.value = "并发上限已更新"; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function move(t: any, delta: number) {
  try { await api.moveTask(t.id, delta); await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function setPri(t: any) {
  try { await api.setPriority(t.id, Number(t.priority)); ok.value = `#${t.id} 优先级已更新`; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function stopTask(t: any) {
  if (!confirm(`停止任务 #${t.id}（${t.userName}）？`)) return;
  try { await api.adminStop(t.id); ok.value = `已停止 #${t.id}`; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function removeTask(t: any) {
  if (!confirm(`从管理员端删除任务 #${t.id} 的记录？（如果用户端还没删除，用户端仍可见；双方都删除后才彻底清除）`)) return;
  try { await api.adminDeleteTask(t.id); ok.value = `已删除 #${t.id}`; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function removeIdle() {
  if (!confirm("从管理员端删除所有已结束任务记录？（用户端仍保留，直到用户也删除后才彻底清除）")) return;
  try {
    const r = await api.adminDeleteIdle();
    ok.value = `已清理 ${r.deleted} 条记录`;
    await refresh();
  } catch (e: any) { error.value = e.message; }
}

function fmtDur(sec: number): string {
  const s = Number(sec || 0);
  if (!s) return "-";
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60);
  return h ? `${h}h${m}m` : `${m}m`;
}

function avgDur(n: any): string {
  const t = Number(n.tasks || 0), s = Number(n.secondsTotal || 0);
  if (!t || !s) return "-";
  return fmtDur(Math.round(s / t));
}

let closeWs: (() => void) | null = null;
onMounted(() => {
  refresh();
  loadHealth();
  closeWs = connectAdmin(
    (evt: any) => {
      if (evt && evt.type === "health") {
        health.value = evt.data;
        wsTicks.value++;
        wsLast.value = new Date().toLocaleTimeString();
        return;
      }
      wsTicks.value++;
      wsLast.value = new Date().toLocaleTimeString();
      // 进度扫描完成：只刷新对应课程那一行（命中 Redis，毫秒级）
      const scope = evt && evt.type === "change" ? String(evt.scope || "") : "";
      if (scope.startsWith("progress:") && proxyUserId.value) {
        const parts = scope.split(":");
        if (parts[1] === String(proxyUserId.value)) {
          const key = parts.slice(2).join(":");
          const row = proxyCourses.value.find((c: any) => c.key === key);
          if (row) checkProgress(row);
          return;
        }
      }
      if (detailId.value === null) refresh();
    },
    (st) => { wsState.value = st; if (st === "open") refresh(); }
  );
  // 纯 WebSocket：不再轮询（连上/收到信号才刷新）
});
onBeforeUnmount(() => {
  closeWs?.();
});
</script>

<template>
  <section v-if="detailId !== null">
    <TaskDetail :task-id="detailId" admin @back="detailId = null" />
  </section>

  <template v-else>
    <div class="admin-tabs">
      <button :class="{ primary: adminTab === 'main' }" @click="adminTab = 'main'">运行管理</button>
      <button :class="{ primary: adminTab === 'quota' }" @click="adminTab = 'quota'">卡密与额度管理</button>
      <button :class="{ primary: adminTab === 'settings' }" @click="adminTab = 'settings'">系统设置</button>
    </div>
    <section v-if="adminTab === 'quota'">
      <QuotaAdmin />
    </section>
    <section v-else-if="adminTab === 'settings'">
      <ContactAdmin />
    </section>
    <section v-else>
    <div class="wsbar">
      <span class="dot" :class="wsState"></span>
      <span class="wstext">
        {{ wsState === "open" ? "实时连接正常"
           : wsState === "connecting" ? "正在连接…"
           : wsState === "denied" ? "实时通道被拒绝（请重新以管理员登录）"
           : "连接断开，重连中…" }}
      </span>
      <span v-if="wsLast" class="hint">最近推送 {{ wsLast }}（累计 {{ wsTicks }} 条）</span>
    </div>
    <p v-if="ok" class="ok">{{ ok }}</p>
    <p v-if="error" class="err">{{ error }}</p>

    <div class="card health-card">
      <div class="health-head">
        <h2>系统健康监控</h2>
        <button class="mini" @click="loadHealth">刷新</button>
      </div>
      <template v-if="health">
        <div class="health-grid">
          <div><span>JVM 运行</span><strong>{{ Math.floor((health.jvm?.uptimeSeconds || 0) / 60) }} 分钟</strong></div>
          <div><span>JVM 内存</span><strong>{{ health.jvm?.heapUsedMb }} / {{ health.jvm?.heapMaxMb }} MB（{{ health.jvm?.heapUsedPercent }}%）</strong></div>
          <div><span>线程数</span><strong>{{ health.jvm?.threadCount }}（峰值 {{ health.jvm?.peakThreadCount }}）</strong></div>
          <div><span>系统 CPU</span><strong>{{ health.system?.cpuLoadPercent ?? health.jvm?.systemLoadAverage ?? "未检测" }}{{ health.system?.cpuLoadPercent != null ? "%" : "" }}</strong></div>
          <div><span>系统内存</span><strong>{{ health.system?.memoryUsedPercent != null ? health.system.memoryUsedPercent + "%" : "未检测" }}</strong></div>
          <div><span>磁盘剩余</span><strong>{{ health.disk?.freeMb }} MB（已用 {{ health.disk?.usedPercent }}%）</strong></div>
          <div><span>数据库</span><strong :class="health.database?.ok ? 'h-ok' : 'h-bad'">{{ health.database?.ok ? "正常 " + health.database?.latencyMs + " ms" : "连接异常" }}</strong></div>
          <div><span>Redis</span><strong :class="health.redis?.ok ? 'h-ok' : 'h-bad'">{{ health.redis?.ok ? "正常 " + health.redis?.latencyMs + " ms" : (health.redis?.error || "连接异常") }}</strong></div>
          <div><span>WebSocket 连接</span><strong>{{ health.websocket?.total ?? "-" }} <small class="h-sub">用户 {{ health.websocket?.user ?? 0 }} / 管理 {{ health.websocket?.admin ?? 0 }} / 任务 {{ health.websocket?.task ?? 0 }} / 登录 {{ health.websocket?.login ?? 0 }}</small></strong></div>
          <div><span>在线用户</span><strong>{{ health.websocket?.onlineUsers ?? "-" }} 人</strong></div>
          <div><span>运行中 / 排队</span><strong>{{ health.tasks?.running }} / {{ health.tasks?.queuePending }}</strong></div>
          <div><span>Python / Chrome 子进程</span><strong>{{ health.processes?.pythonChildProcesses }} / {{ health.processes?.chromeDescendantProcesses }}</strong></div>
          <div><span>最近任务启动</span><strong>{{ health.tasks?.lastStartedAt || "-" }}</strong></div>
        </div>
        <p class="hint">通过管理端 WebSocket 实时推送（约每 3 秒），只读真实运行数据；WebSocket 连接数、在线用户、Redis、JVM、磁盘、数据库与任务均为实时采集。</p>
      </template>
      <p v-else class="hint">正在读取健康状态…</p>
    </div>

    <h2>同时运行上限</h2>
    <div class="row-form">
      <input v-model.number="conc.poolSize" type="number" min="1" max="20" class="q" />
      <span class="hint">当前运行 {{ conc.running }} 个；改完立即生效</span>
      <button class="primary" @click="saveConcurrency">保存</button>
    </div>

    <h2>用户管理</h2>
    <div class="row-form">
      <input v-model="userKeyword" class="search" placeholder="搜索姓名 / 账号 / 模型 / 封禁板块"
             @input="resetUserPage" />
      <button v-if="userKeyword" @click="userKeyword = ''; resetUserPage()">清除</button>
      <span class="hint">共 {{ filteredUsers.length }} 人</span>
    </div>
    <table class="cards">
      <thead>
        <tr><th>ID</th><th>账号</th><th>昵称</th><th>管理员</th><th>运行中</th><th>配额</th>
          <th>封禁</th><th>板块</th><th>AI</th><th></th></tr>
      </thead>
      <tbody>
        <tr v-for="u in pagedUsers" :key="u.id">
          <td data-label="ID">#{{ u.id }}</td>
          <td data-label="账号" class="mono">{{ u.account }}</td>
          <td data-label="昵称">{{ u.name }}</td>
          <td data-label="管理员">{{ u.isAdmin ? "是" : "" }}</td>
          <td data-label="运行中">
            <span class="st-badge" :class="u.running ? 'st-running' : 'st-pending'">
              {{ u.running ? "运行中" : "空闲" }}</span>
          </td>
          <td data-label="配额"><input v-model.number="u.quota" class="q" /></td>
          <td data-label="封禁">
            <span v-if="u.isAdmin" class="small off">不可封禁</span>
            <label v-else class="switch">
              <input type="checkbox" v-model="u.banned" @change="toggleBanned(u)" /><span></span>
            </label>
          </td>
          <td data-label="板块" class="mods grid">
            <button v-for="m in MODULES" :key="m.key" class="chip"
                    :class="{ banned: banList(u).includes(m.key) }"
                    @click="toggleModule(u, m.key)">{{ m.label }}</button>
          </td>
          <td data-label="AI">
            <span v-if="u.aiConfigured" class="mono small">{{ u.aiKeyMasked }}</span>
            <span v-else class="small off">未配置</span>
            <button class="mini" @click="showConfig(u)">查看</button>
          </td>
          <td data-label="操作" class="mods">
            <button class="mini" @click="showQuota(u)">查看额度</button>
            <button @click="saveQuota(u)">保存配额</button>
          </td>
        </tr>
      </tbody>
    </table>
    <div class="pager" v-if="userPageCount > 1">
      <button :disabled="userPage <= 1" @click="userPage = 1">«</button>
      <button :disabled="userPage <= 1" @click="userPage--">上一页</button>
      <span class="pn">{{ userPage }} / {{ userPageCount }}</span>
      <button :disabled="userPage >= userPageCount" @click="userPage++">下一页</button>
      <button :disabled="userPage >= userPageCount" @click="userPage = userPageCount">»</button>
    </div>


    <ProxyPanel />

    <h2>任务队列（按顺序执行）</h2>
    <table v-if="queue.length" class="cards">
      <thead><tr><th>顺序</th><th>ID</th><th>用户</th><th>备注</th><th>优先级</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="(t, i) in queue" :key="t.id">
          <td data-label="顺序">{{ i + 1 }}</td>
          <td data-label="ID">#{{ t.id }}</td>
          <td data-label="用户">{{ t.userId }}</td>
          <td data-label="备注">{{ t.account }}</td>
          <td data-label="优先级"><input v-model.number="t.priority" class="q" /></td>
          <td data-label="操作" class="mods">
            <button class="chip" @click="move(t, 1)">↑ 上移</button>
            <button class="chip" @click="move(t, -1)">↓ 下移</button>
            <button class="mini" @click="setPri(t)">保存</button>
          </td>
        </tr>
      </tbody>
    </table>
    <p v-else class="hint">当前没有排队中的任务</p>

    <h2>全部任务</h2>
    <div class="row-form">
      <button class="danger" @click="removeIdle">删除管理员端所有已结束任务记录</button>
      <button @click="refresh">刷新</button>
    </div>
    <table class="cards">
      <thead><tr><th>ID</th><th>用户</th><th>备注</th><th>状态</th><th>创建时间</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="t in pagedTasks" :key="t.id">
          <td data-label="ID">#{{ t.id }}</td>
          <td data-label="用户">{{ t.userName }}</td>
          <td data-label="备注">{{ t.account }}</td>
          <td data-label="状态"><span class="st-badge" :class="statusClass(t.status)">{{ statusText(t.status) }}</span></td>
          <td data-label="创建" class="mono">{{ t.createdAt }}</td>
          <td data-label="操作" class="mods">
            <button class="chip" @click="detailId = t.id">详情</button>
            <button v-if="t.status === 'RUNNING'" class="chip" @click="stopTask(t)">停止</button>
            <button class="danger" @click="removeTask(t)">删除</button>
          </td>
        </tr>
        <tr v-if="!pagedTasks.length"><td colspan="7" class="hint">没有任务记录</td></tr>
      </tbody>
    </table>

    <div class="pager" v-if="pageCount > 1">
      <button :disabled="page <= 1" @click="page = 1">«</button>
      <button :disabled="page <= 1" @click="page--">上一页</button>
      <span class="pn">{{ page }} / {{ pageCount }}</span>
      <button :disabled="page >= pageCount" @click="page++">下一页</button>
      <button :disabled="page >= pageCount" @click="page = pageCount">»</button>
    </div>


    <div v-if="cfgOpen" class="modal">
      <div class="dialog">
        <h3>{{ cfgUser?.account }} 的 AI 配置</h3>
        <pre class="mono box">{{ cfgJson }}</pre>
        <div class="bar"><button @click="cfgOpen = false">关闭</button></div>
      </div>
    </div>

    <div v-if="quotaOpen" class="modal">
      <div class="dialog quota-dialog">
        <h3>{{ quotaUser?.name || quotaUser?.account }} 的额度</h3>
        <p class="hint">账号：{{ quotaUser?.account || "-" }}（用户 ID #{{ quotaUser?.id }}）</p>
        <p v-if="quotaLoading" class="hint">正在读取额度…</p>
        <p v-else-if="quotaError" class="err">{{ quotaError }}</p>
        <template v-else-if="quotaData">
          <div class="q-summary">
            <div class="qbox"><span>通用额度可用</span><strong>{{ sumQuota("GENERAL") }} 门</strong></div>
            <div class="qbox"><span>最近 {{ quotaData.launches?.windowHours || 24 }} 小时启动</span><strong>{{ quotaData.launches?.confirmedCount || 0 }} 次已确认<em v-if="quotaData.launches?.reservedCount"> · {{ quotaData.launches?.reservedCount }} 预占中</em></strong></div>
            <div class="qbox"><span>窗口内剩余启动次数</span><strong>{{ quotaData.launches?.remaining < 0 ? "不限" : quotaData.launches?.remaining }}</strong></div>
            <div class="qbox"><span>单次最多课程数</span><strong>{{ quotaData.limits?.maxCourses > 0 ? quotaData.limits.maxCourses + " 门" : "不限" }}</strong></div>
          </div>
          <table class="q-table">
            <thead><tr><th>额度类型</th><th>适用范围</th><th>总额度</th><th>已消耗</th><th>预占中</th><th>可用</th></tr></thead>
            <tbody>
              <tr v-for="g in quotaData.grants" :key="g.id">
                <td><span class="q-kind" :class="'qk-' + String(g.quotaType || '').toLowerCase()">{{ quotaTypeLabel(g.quotaType) }}</span></td>
                <td>{{ quotaTargetLabel(g) }}</td>
                <td>{{ g.totalQuota }} 门</td>
                <td>{{ g.usedQuota }} 门</td>
                <td>{{ g.reservedQuota }} 门</td>
                <td><strong>{{ g.availableQuota }} 门</strong></td>
              </tr>
              <tr v-if="!quotaData.grants?.length"><td colspan="6" class="hint">该学生暂无课程额度（卡密系统关闭期间不校验课程额度；开启后需兑换卡密或由管理员发放）</td></tr>
            </tbody>
          </table>
          <p class="hint">管理员代开学生任务同样会按上述额度规则扣除该学生的额度；任务进入正式启动确认后才扣除，确认前失败会释放预占。</p>
        </template>
        <div class="bar"><button @click="quotaOpen = false">关闭</button></div>
      </div>
    </div>
  </section>
  </template>
</template>

<style scoped>
.health-card { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 12px 14px; margin: 10px 0 16px; }
.health-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.health-head h2 { margin: 0; font-size: 15px; }
.health-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 8px 14px; margin: 10px 0 6px; }
.health-grid div { display: flex; flex-direction: column; gap: 2px; font-size: 12px; color: #8fa3c0; background: rgba(255,255,255,.025); border: 1px solid #202b3b; border-radius: 8px; padding: 7px 10px; }
.health-grid strong { color: #dfe9ff; font-size: 12.5px; font-weight: 600; }
.health-grid .h-sub { display: block; color: #8fa3c0; font-weight: 400; font-size: 11px; margin-top: 2px; }
.health-grid .h-ok { color: #6fe3a1; } .health-grid .h-bad { color: #ff9a9a; }
.quota-dialog { width: min(780px, 94vw); max-height: 86vh; overflow: auto; }
.q-summary { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 8px; margin: 10px 0 12px; }
.qbox { background: #101824; border: 1px solid #223044; border-radius: 9px; padding: 8px 10px; display: flex; flex-direction: column; gap: 3px; font-size: 12px; color: #8fa3c0; }
.qbox strong { color: #edf3ff; font-size: 14px; }
.qbox em { font-style: normal; font-size: 11px; color: #ffd166; }
.q-table { width: 100%; border-collapse: collapse; font-size: 12.5px; margin: 6px 0 8px; }
.q-table th { text-align: left; color: #8fa3c0; font-weight: 500; padding: 7px 8px; border-bottom: 1px solid #223044; white-space: nowrap; }
.q-table td { padding: 8px; border-bottom: 1px solid #1c2636; color: #d7e2f2; }
.q-kind { display: inline-flex; padding: 2px 8px; border-radius: 99px; font-size: 11.5px; border: 1px solid transparent; white-space: nowrap; }
.qk-general { color: #8fb4ff; background: rgba(106,168,255,.12); border-color: rgba(106,168,255,.3); }
.qk-course { color: #6fe3a1; background: rgba(70,192,122,.12); border-color: rgba(70,192,122,.3); }
.qk-section { color: #ffc78b; background: rgba(255,184,107,.11); border-color: rgba(255,184,107,.3); }
.admin-tabs { display: flex; gap: 8px; margin-bottom: 14px; flex-wrap: wrap; }
.wsbar { display: flex; align-items: center; gap: 8px; margin-bottom: 12px;
          padding: 8px 12px; border: 1px solid var(--line); border-radius: 10px;
          background: #11161f; font-size: 13px; }
.dot { width: 9px; height: 9px; border-radius: 50%; background: #8b97a9; }
.dot.open { background: #46c07a; box-shadow: 0 0 8px rgba(70,192,122,.7); }
.dot.connecting { background: #e8a33d; animation: blink 1s infinite; }
.dot.closed { background: #ef5b6b; }
@keyframes blink { 0%,100% { opacity: 1 } 50% { opacity: .3 } }
.q { width: 64px; }
.search { flex: 1 1 240px; min-width: 0; }
.proxycard { border: 1px solid var(--line); border-radius: 12px; padding: 14px; background: #11161f; margin-bottom: 8px; }
.prov { min-width: 220px; }
.modules { display: flex; gap: 8px; flex-wrap: wrap; margin: 10px 0; }
.sw { display: flex; align-items: center; gap: 6px; padding: 8px 12px; border: 1px solid var(--line); border-radius: 10px; font-size: 13px; }
.sw.dis { opacity: .45; }
.courselist { max-height: 260px; overflow: auto; border: 1px solid var(--line); border-radius: 10px; padding: 8px; margin-bottom: 10px; }
.cline { display: flex; gap: 8px; align-items: center; padding: 7px 8px; border-radius: 8px; font-size: 13px; }
.cline:hover { background: rgba(255,255,255,.03); }
.cline.picked { background: #16203a; }
.pg { color: #8fb4ff; font-size: 11px; margin-left: auto; }
.ct { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.small { font-size: 12px; }
.off { color: #7f8b9e; }
.err { color: #ff6b6b; }
.ok { color: #7fd18b; font-size: 12px; }
.hint { color: #7f8b9e; font-size: 12px; }
.mods { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
/* 板块四个按钮排成 2×2，保证每一行高度、基线完全一样 */
.mods.grid { display: grid; grid-template-columns: repeat(2, 68px); gap: 6px; justify-content: start; }
.mods.grid .chip { width: 68px; padding: 4px 0; text-align: center; }
/* 四个板块按钮统一宽度，避免 "视频" 短、"章节测验" 长 造成视觉错位 */
.mods .chip { flex: 0 0 auto; min-width: 62px; text-align: center; line-height: 1.4; }
.chip { font-size: 12px; padding: 3px 8px; border-radius: 999px; background: #1a1f29; border: 1px solid #2b3240; }
.chip.banned { background: #3a1f1f; border-color: #7a2c2c; color: #ff9a9a; text-decoration: line-through; }
.mini { font-size: 11px; padding: 2px 6px; margin-left: 6px; }
.danger { border-color: #7a2c2c; color: #ff9a9a; font-size: 12px; padding: 6px 12px; }
.switch input { display: none; }
.switch span { display: inline-block; width: 38px; height: 20px; border-radius: 999px; background: #2b3240; position: relative; cursor: pointer; }
.switch span::after { content: ""; position: absolute; top: 3px; left: 3px; width: 14px; height: 14px; border-radius: 50%; background: #8b97a9; transition: .15s; }
.switch input:checked + span { background: #7a2c2c; }
.switch input:checked + span::after { left: 21px; background: #fff; }
.row-form { display: flex; gap: 8px; margin-bottom: 12px; align-items: center; flex-wrap: wrap; }
.pager { display: flex; gap: 8px; align-items: center; justify-content: center; margin-top: 12px; }
.pn { color: var(--muted); font-size: 13px; min-width: 60px; text-align: center; }
.modal { position: fixed; inset: 0; background: rgba(0,0,0,.65); display: grid; place-items: center; }
.dialog { background: #141a24; border: 1px solid #2b3240; border-radius: 14px; padding: 18px; width: 520px; }
.box { background: #0b0e13; border: 1px solid #1d2430; border-radius: 8px; padding: 10px; max-height: 300px; overflow: auto; }
.bar { display: flex; justify-content: flex-end; margin-top: 10px; }

/* ---------------------------------------------------------------- 移动端 ---- */
@media (max-width: 900px) {
  .prov { min-width: 0; width: 100%; }
  .modules { display: grid; grid-template-columns: repeat(2, 1fr); }
  .courselist { max-height: 45vh; }
  .row-form button { flex: 1 1 auto; }
  /* 表格 → 卡片：一行一张卡，每个字段带标签 */
  table.cards { display: block; white-space: normal; }
  table.cards thead { display: none; }
  table.cards tbody { display: block; }
  table.cards tr {
    display: block;
    border: 1px solid var(--line);
    border-radius: 12px;
    background: #11161f;
    padding: 10px 12px;
    margin-bottom: 10px;
  }
  table.cards td {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding: 6px 0;
    border: none;
    white-space: normal;
    font-size: 13px;
  }
  table.cards td::before {
    content: attr(data-label);
    color: var(--muted);
    font-size: 12px;
    flex: 0 0 auto;
  }
  table.cards td.mods { justify-content: flex-end; flex-wrap: wrap; align-items: center; gap: 8px; }
  /* 手机端：板块四格等分整行，不再固定 72px 导致溢出/错位 */
  table.cards td.mods.grid {
    display: flex;
    gap: 6px;
    width: 100%;
    flex-wrap: nowrap;
    justify-content: flex-start;
    align-items: center;
  }
  table.cards td.mods.grid .chip {
    flex: 1 1 0;
    min-width: 0;
    width: auto;
    padding: 6px 2px;
    font-size: 11px;
    line-height: 1.2;
    text-align: center;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  table.cards td.mods.grid::before { flex: 0 0 auto; margin-right: 2px; }
  table.cards td.mods::before { margin-right: auto; }
  table.cards tr:hover { background: #11161f; }
  .dialog { width: auto; max-width: 92vw; }
  .pager button { padding: 6px 10px; font-size: 12px; }
}
</style>
