<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { api } from "../api";
import { connectTask, type WsState } from "../ws";
import LaneCard from "../components/LaneCard.vue";

type LogLevel = "DEBUG" | "INFO" | "WARN" | "ERROR" | "FATAL";
type LogChannel = "system" | "video" | "doc" | "quiz" | "hw";
interface LogItem {
  id: number;
  seq?: number;
  level: LogLevel;
  channel: LogChannel;
  msg: string;
  ts?: number;
}

const props = defineProps<{ taskId: number; admin?: boolean }>();
const emit = defineEmits<{ (e: "back"): void }>();
const nameMap: Record<string, string> = { video: "视频", doc: "文档", quiz: "章节测验", hw: "作业" };
const lanes = reactive<Record<string, any>>({});
const logs = ref<LogItem[]>([]);
let logItemId = 0;
const activeChannel = ref<LogChannel>("system");
const autoScroll = ref(true);
const logBox = ref<HTMLElement | null>(null);

const CHANNELS: { key: LogChannel; label: string }[] = [
  { key: "system", label: "系统" },
  { key: "video", label: "视频" },
  { key: "doc", label: "文档" },
  { key: "quiz", label: "章节测验" },
  { key: "hw", label: "作业" },
];
const LEVELS: LogLevel[] = ["DEBUG", "INFO", "WARN", "ERROR", "FATAL"];

function normLevel(raw: any): LogLevel {
  const s = String(raw || "INFO").trim().toUpperCase();
  if (s === "WARNING" || s === "WARN") return "WARN";
  if (s === "CRITICAL" || s === "FATAL") return "FATAL";
  if (s === "DEBUG" || s === "INFO" || s === "ERROR") return s as LogLevel;
  return "INFO";
}

function normChannel(raw: any): LogChannel {
  const s = String(raw || "system").trim().toLowerCase();
  if (s === "video" || s === "doc" || s === "quiz" || s === "hw" || s === "system") return s as LogChannel;
  if (s === "document" || s === "audio" || s === "book") return "doc";
  if (s === "homework") return "hw";
  if (s === "exam" || s === "chapter") return "quiz";
  return "system";
}

function channelLabel(k: LogChannel): string {
  return CHANNELS.find((c) => c.key === k)?.label || "系统";
}

function appendLog(level: any, channel: any, msg: any, opt?: { seq?: number; ts?: number }) {
  const item: LogItem = {
    id: ++logItemId,
    seq: opt?.seq,
    level: normLevel(level),
    channel: normChannel(channel),
    msg: String(msg ?? ""),
    ts: opt?.ts,
  };
  logs.value = [...logs.value.slice(-999), item];
}

function makeLogItem(level: any, channel: any, msg: any, opt?: { seq?: number; ts?: number }): LogItem {
  return {
    id: ++logItemId,
    seq: opt?.seq,
    level: normLevel(level),
    channel: normChannel(channel),
    msg: String(msg ?? ""),
    ts: opt?.ts,
  };
}

function fmtTime(ts?: number): string {
  if (!ts) return "--:--:--";
  try {
    return new Date(ts).toLocaleTimeString("zh-CN", { hour12: false });
  } catch {
    return "--:--:--";
  }
}

const channelLogs = computed(() => logs.value.filter((l) => l.channel === activeChannel.value));
// 只要任务日志里出现 ERROR 或 FATAL（含 CRITICAL 归一为 FATAL），就在用户端日志面板给出醒目提示
const hasSevereLog = computed(() => logs.value.some((l) => l.level === "ERROR" || l.level === "FATAL"));
const channelCounts = computed<Record<LogChannel, number>>(() => {
  const m: Record<LogChannel, number> = { system: 0, video: 0, doc: 0, quiz: 0, hw: 0 };
  for (const l of logs.value) m[l.channel] += 1;
  return m;
});

const status = ref("");
/** 状态中文名 + 颜色，和任务列表保持一致 */
const STATUS: Record<string, { text: string; cls: string }> = {
  RUNNING: { text: "运行中", cls: "run" },
  PENDING: { text: "排队中", cls: "wait" },
  DONE: { text: "完成", cls: "done" },
  FAILED: { text: "失败", cls: "fail" },
  STOPPED: { text: "中断", cls: "stop" },
};
const statusInfo = computed(
  () => STATUS[(status.value || "").toUpperCase()] || { text: status.value || "未知", cls: "wait" },
);
const queueInfo = ref("");
const wsState = ref<WsState>("connecting");
const wsLabel = computed(() => {
  if (wsState.value === "open") return "实时连接正常";
  if (wsState.value === "connecting") return "正在连接…";
  if (wsState.value === "denied") return "连接被拒绝";
  return "连接已断开";
});
const captcha = ref<{ image: string; attempt: number } | null>(null);
const captchaInput = ref("");
const scan = ref<{ tip: string; image?: string } | null>(null);
const notice = ref("");
const manual = ref<{ course?: string; chapter?: string; title?: string; reason?: string }[]>([]);
let close: (() => void) | null = null;

const seenSeq = new Set<number>();
let lastSeq = 0;

function apply(evt: any, fromWs = false) {
  if (scan.value && (evt.type === "lane" && (evt.ratio || 0) > 0)) {
    scan.value = null;      // 人脸/扫码完成、进度恢复 → 自动收起
  }
  if (evt.type === "lane") {
    lanes[evt.lane] = { ...(lanes[evt.lane] || {}), ...evt };
  } else if (evt.type === "log") {
    if (fromWs) {
      // WS 带 seq：只追加比已知更大的，天然去重
      const seq = Number(evt.seq || 0);
      if (!seq || seq <= lastSeq) return;
      lastSeq = seq;
      seenSeq.add(seq);
    }
    appendLog(evt.level, evt.channel, evt.msg, {
      seq: Number(evt.seq || 0) || undefined,
      ts: evt.ts ? Number(evt.ts) : (fromWs ? Date.now() : undefined),
    });
  } else if (evt.type === "captcha") {
    captcha.value = { image: evt.image, attempt: evt.attempt };
    captchaInput.value = "";
  } else if (evt.type === "scan") {
    scan.value = { tip: evt.tip || "请用学习通 App 扫码 / 完成人脸", image: evt.image || "" } as any;
  } else if (evt.type === "retry") {
    if (evt.taskId) notice.value = `已自动重试：新任务 #${evt.taskId}（可在任务列表查看）`;
    else notice.value = `人脸/扫码失败，${evt.in} 秒后自动重试（第 ${evt.attempt} 次）`;
  } else if (evt.type === "status") {
    status.value = evt.status;
  } else if (evt.type === "manual") {
    // 两种模式都没刷过的视频：任务结束时由 bridge 推过来，弹窗让用户自己播
    manual.value = Array.isArray(evt.items) ? evt.items : [];
  } else if (evt.type === "task") {
    status.value = evt.status;
    appendLog(evt.status === "finished" ? "INFO" : "ERROR", "system",
      `== 任务结束：${evt.status} ==`, { ts: Date.now() });
  }
}

async function submitCaptcha() {
  if (!captcha.value) return;
  try { await api.captcha(props.taskId, captchaInput.value.trim()); notice.value = "已提交验证码"; }
  catch (e: any) { notice.value = e.message; }
  captcha.value = null;
}

async function stopTask() {
  if (!confirm(`停止任务 #${props.taskId}？`)) return;
  try {
    if (props.admin) await api.adminStop(props.taskId);
    else await api.stop(props.taskId);
    notice.value = "已发送停止指令";
    await syncStatus();
  } catch (e: any) { notice.value = e.message; }
}

async function retry() {
  scan.value = null;
  try {
    const r = await api.resume(props.taskId);
    notice.value = `已重新排队：新任务 #${r.taskId}`;
  } catch (e: any) { notice.value = e.message; }
}

async function loadEvents() {
  try {
    const evts = props.admin ? await api.adminEvents(props.taskId) : await api.events(props.taskId);
    // 日志：按 seq 顺序整体重建（保证两端看到的一样、且不重复）；历史无 channel 的旧事件归入系统
    const rebuilt: LogItem[] = [];
    for (const e of evts as any[]) {
      let obj: any;
      try { obj = JSON.parse(e.payload); } catch { continue; }
      const seq = Number(e.seq || 0);
      if (obj.type === "log") {
        rebuilt.push(makeLogItem(obj.level, obj.channel, obj.msg, {
          seq: seq || undefined,
          ts: obj.ts ? Number(obj.ts) : undefined,
        }));
      } else if (obj.type === "task") {
        rebuilt.push(makeLogItem(obj.status === "finished" ? "INFO" : "ERROR", "system",
          `== 任务结束：${obj.status} ==`, { seq: seq || undefined, ts: Date.now() }));
      } else {
        // 非日志事件：只在第一次见到时应用（lane/captcha/scan/status 等）
        if (!seq || !seenSeq.has(seq)) {
          if (seq) seenSeq.add(seq);
          apply(obj, false);
        }
      }
    }
    logs.value = rebuilt.slice(-1000);
    const maxSeq = (evts as any[]).reduce((m, e) => Math.max(m, Number(e.seq || 0)), 0);
    if (maxSeq > lastSeq) lastSeq = maxSeq;
  } catch (e: any) {
    notice.value = "读取日志失败: " + (e?.message || e);
    console.warn("[events] 读取失败", e);
  }
}

async function syncStatus() {
  try {
    const list = props.admin ? await api.adminTasks() : await api.tasks();
    const me = list.find((t: any) => t.id === props.taskId);
    if (!me) return;
    status.value = me.status;
    if (me.status === "PENDING") {
      queueInfo.value = me.queuePos
        ? `队列第 ${me.queuePos} 位，等待中…`
        : "排队中，等待前面的任务结束…";
    } else if (me.status === "RUNNING") {
      queueInfo.value = "";
    }
  } catch { /* 忽略 */ }
}

let opening = false;

async function open() {
  if (opening) return;
  opening = true;
  close?.();
  logs.value = [];
  lastSeq = 0;
  seenSeq.clear();
  activeChannel.value = "system";
  autoScroll.value = true;
  for (const k of Object.keys(lanes)) delete lanes[k];
  try {
    await syncStatus();
    await loadEvents();
  } catch {}
  opening = false;
  close = connectTask(props.taskId, (e: any) => apply(e, true),
      (st) => { wsState.value = st; },
      () => { loadEvents(); });   // 每次(重)连都回填一次，补上断线期间的日志
  syncStatus();
}

onMounted(open);
watch(() => props.taskId, open);
onBeforeUnmount(() => { close?.(); });

// 日志自动滚到底：用户往上翻时暂停自动滚动，底部给「回到底部」按钮
async function scrollToBottom() {
  await nextTick();
  const el = logBox.value;
  if (el) el.scrollTop = el.scrollHeight;
}

function onLogScroll() {
  const el = logBox.value;
  if (!el) return;
  autoScroll.value = el.scrollHeight - el.scrollTop - el.clientHeight < 36;
}

function onToBottom() {
  autoScroll.value = true;
  scrollToBottom();
}

watch(
  () => channelLogs.value.length,
  () => { if (autoScroll.value) scrollToBottom(); },
);
watch(activeChannel, () => {
  autoScroll.value = true;
  scrollToBottom();
});
</script>

<template>
  <section class="task-detail">
    <div class="task-head">
      <div class="task-heading">
        <div class="eyebrow">TASK DETAIL</div>
        <h2 class="task-title">
          任务 #{{ taskId }}
          <span class="badge" :class="statusInfo.cls">
            <i v-if="status === 'RUNNING'" class="dot" />{{ statusInfo.text }}
          </span>
        </h2>
        <div class="task-meta">
          <span class="ws-pill" :class="wsState"><i class="wsdot" />{{ wsLabel }}</span>
          <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>
          <button v-if="wsState === 'denied' || wsState === 'closed'" type="button" class="reconnect" @click="open">
            点此重连
          </button>
        </div>
      </div>
      <div class="task-actions">
        <button type="button" class="backBtn" @click="emit('back')">← 返回列表</button>
        <button v-if="status === 'RUNNING' || status === 'PENDING'" class="stopBtn" @click="stopTask">停止任务</button>
      </div>
    </div>

    <div class="lanes">
      <LaneCard v-for="k in ['video','doc','quiz','hw']" :key="k"
        :tone="k" :name="nameMap[k]" :title="lanes[k]?.title || ''" :ratio="lanes[k]?.ratio || 0"
        :done="lanes[k]?.done || 0" :fail="lanes[k]?.fail || 0"
        :pending="lanes[k]?.pending || 0" :detail="lanes[k]?.detail || ''"
        :enabled="lanes[k]?.enabled !== false" />
    </div>

    <div v-if="notice" class="notice">{{ notice }}</div>

    <div v-if="captcha" class="modal">
      <div class="box">
        <h3>需要人工验证码（第 {{ captcha.attempt }} 次）</h3>
        <img :src="`data:image/png;base64,${captcha.image}`" alt="captcha" />
        <div class="row">
          <input v-model="captchaInput" placeholder="输入验证码" @keyup.enter="submitCaptcha" />
          <button class="primary" @click="submitCaptcha">提交</button>
        </div>
      </div>
    </div>

    <div v-if="scan" class="modal">
      <div class="box">
        <h3>需要在手机上完成</h3>
        <p>{{ scan.tip }}</p>
        <img v-if="scan.image" :src="`data:image/png;base64,${scan.image}`" alt="scan" />
        <p class="tip">用手机学习通完成人脸/扫码后，进度恢复这里会自动收起；也可以点下面的按钮立即重试。</p>
        <div class="row">
          <button class="primary" @click="retry">我已完成，立即重试</button>
          <button @click="scan = null">知道了</button>
        </div>
      </div>
    </div>

    <div v-if="manual.length" class="modal">
      <div class="box manual">
        <h3>这些视频需要你手动播放</h3>
        <p class="tip">api 与 browser 两种模式都未能通过，请打开学习通自行播放。</p>
        <ul>
          <li v-for="(m, i) in manual" :key="i">
            <div class="m-title">{{ m.title || "(未命名视频)" }}</div>
            <div class="m-meta">{{ [m.course, m.chapter].filter(Boolean).join(" · ") }}</div>
            <div class="m-reason" v-if="m.reason">{{ m.reason }}</div>
          </li>
        </ul>
        <div class="row">
          <button class="primary" @click="manual = []">我知道了</button>
        </div>
      </div>
    </div>

    <!-- 分板块日志：视频 / 文档 / 章节测验 / 作业 / 系统 -->
    <div class="log-panel">
      <div class="log-head">
        <div class="log-title">
          <span class="log-title-icon">▤</span>
          <h3>运行日志</h3>
          <span class="log-count">{{ channelLogs.length }} 条</span>
        </div>
        <div class="log-legend">
          <span v-for="lv in LEVELS" :key="lv" class="legend-item" :class="`lv-${lv.toLowerCase()}`">
            <i></i>{{ lv }}
          </span>
        </div>
      </div>

      <div class="channel-tabs" role="tablist" aria-label="日志板块">
        <button v-for="ch in CHANNELS" :key="ch.key" type="button" role="tab"
          :aria-selected="activeChannel === ch.key"
          class="channel-tab" :class="[`ch-${ch.key}`, { active: activeChannel === ch.key }]"
          @click="activeChannel = ch.key">
          <i class="ch-dot"></i>{{ ch.label }}<span class="tab-count">{{ channelCounts[ch.key] }}</span>
        </button>
      </div>

      <div class="log-alert-slot" aria-live="polite">
        <div v-if="!admin && hasSevereLog" class="log-alert" role="alert">
          <span class="log-alert-icon">!</span>
          <span><strong>疑似存在无法自行处理的错误，请联系管理员或开发者处理。</strong> 同时请将日志一同提交给管理员或开发者。</span>
        </div>
      </div>

      <div class="log-wrap">
        <div ref="logBox" class="log-scroll mono" @scroll="onLogScroll">
          <div v-if="!channelLogs.length" class="log-empty">
            <div class="empty-dots">· · ·</div>
            <div>暂无「{{ channelLabel(activeChannel) }}」日志</div>
          </div>
          <div v-for="l in channelLogs" :key="l.id" class="log-row" :class="`lv-${l.level.toLowerCase()}`">
            <span class="lv-badge">{{ l.level }}</span>
            <span class="log-time">{{ fmtTime(l.ts) }}</span>
            <span class="log-msg">{{ l.msg }}</span>
          </div>
        </div>
        <button v-if="!autoScroll && channelLogs.length" type="button" class="to-bottom" @click="onToBottom">
          ↓ 回到底部
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.task-detail { display: flex; flex-direction: column; gap: 16px; width: 100%; max-width: 100%; min-width: 0; box-sizing: border-box; }

/* ------------------------------------------------------------ 任务头部 ---- */
.task-head {
  display: flex; align-items: center; justify-content: space-between; gap: 16px;
  padding: 18px 20px; border-radius: 16px;
  height: 116px; min-height: 116px; box-sizing: border-box; overflow: hidden;
  background: linear-gradient(135deg, rgba(23,31,45,.94), rgba(16,22,33,.92));
  border: 1px solid #26344a;
  box-shadow: 0 14px 34px rgba(0,0,0,.22);
}
.task-heading { min-width: 0; height: 100%; display: flex; flex-direction: column; justify-content: center; overflow: hidden; }
.eyebrow { font-size: 10px; font-weight: 600; letter-spacing: 1.8px; color: #6f86ad; }
.task-title {
  margin: 6px 0 8px; padding: 0; font-size: 20px; font-weight: 650; line-height: 28px;
  color: #eef4ff; display: flex; align-items: center; flex-wrap: wrap; gap: 10px;
}
.task-meta { display: flex; align-items: center; flex-wrap: nowrap; gap: 8px; font-size: 12px; color: var(--muted); height: 24px; overflow: hidden; }
.ws-pill {
  display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px;
  border-radius: 99px; border: 1px solid var(--line); background: rgba(255,255,255,.035);
  color: #9fb0c8; font-size: 12px;
}
.ws-pill .wsdot { width: 7px; height: 7px; border-radius: 50%; background: #8b97a9; display: inline-block; }
.ws-pill.open { color: #7ee2a8; border-color: rgba(70,192,122,.28); background: rgba(70,192,122,.08); }
.ws-pill.open .wsdot { background: #46c07a; box-shadow: 0 0 8px rgba(70,192,122,.7); }
.ws-pill.connecting { color: #ffd166; border-color: rgba(232,163,61,.28); background: rgba(232,163,61,.08); }
.ws-pill.connecting .wsdot { background: #e8a33d; animation: blink 1s infinite; }
.ws-pill.closed, .ws-pill.denied { color: #ff9a9a; border-color: rgba(239,91,107,.28); background: rgba(239,91,107,.08); }
.ws-pill.closed .wsdot, .ws-pill.denied .wsdot { background: #ef5b6b; }
@keyframes blink { 0%,100% { opacity: 1 } 50% { opacity: .3 } }
.queueTag { font-size: 12px; padding: 3px 10px; border-radius: 99px; background: #1e2a3d; color: #8fb4ff; border: 1px solid rgba(106,168,255,.22); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 260px; }
.reconnect { background: transparent; border: none; padding: 2px 4px; font-size: 12px; color: #ffb86b; cursor: pointer; text-decoration: underline; text-underline-offset: 3px; }
.task-actions { flex: 0 0 auto; display: flex; align-items: center; gap: 8px; min-height: 34px; }
.backBtn { font-size: 12px; padding: 7px 12px; border-radius: 9px; color: #cfe0ff; background: rgba(255,255,255,.04); border: 1px solid var(--line); white-space: nowrap; }
.backBtn:hover { background: rgba(255,255,255,.09); border-color: #3a4d68; }
.stopBtn { font-size: 12px; padding: 7px 14px; border-radius: 9px; border-color: #7a2c2c; color: #ff9a9a; background: rgba(122,44,44,.16); }
.stopBtn:hover { background: rgba(122,44,44,.32); }

/* 状态徽标（与任务列表一致：运行中绿 / 失败红 / 完成蓝 / 中断黄 / 排队灰） */
.badge {
  display: inline-flex; align-items: center; gap: 5px;
  padding: 3px 10px; border-radius: 99px; min-width: 70px; justify-content: center;
  font-size: 12px; font-weight: 500; white-space: nowrap;
  border: 1px solid transparent;
}
.badge .dot { width: 6px; height: 6px; border-radius: 50%; background: currentColor; animation: pulse 1.1s ease-in-out infinite; }
@keyframes pulse { 0%, 100% { opacity: 1; transform: scale(1); } 50% { opacity: .35; transform: scale(.75); } }
.badge.run  { color: #3ddc84; background: rgba(61,220,132,.14); border-color: rgba(61,220,132,.34); }
.badge.fail { color: #ff6b6b; background: rgba(255,107,107,.14); border-color: rgba(255,107,107,.34); }
.badge.done { color: #6aa8ff; background: rgba(106,168,255,.14); border-color: rgba(106,168,255,.34); }
.badge.stop { color: #ffc43d; background: rgba(255,196,61,.14); border-color: rgba(255,196,61,.34); }
.badge.wait { color: #9aa6b8; background: rgba(154,166,184,.12); border-color: rgba(154,166,184,.26); }

/* ------------------------------------------------------------ 泳道 ---- */
.lanes { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.notice { color: #7fd18b; font-size: 12.5px; padding: 9px 12px; border-radius: 10px; background: rgba(70,192,122,.08); border: 1px solid rgba(70,192,122,.2); }

/* ------------------------------------------------------------ 日志面板 ---- */
.log-panel {
  background: linear-gradient(180deg, rgba(20,27,40,.96), rgba(12,17,26,.97));
  border: 1px solid #253246; border-radius: 16px; padding: 16px;
  box-shadow: 0 16px 40px rgba(0,0,0,.24);
}
.log-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: nowrap; height: 28px; margin-bottom: 12px; overflow: hidden; }
.log-title { display: flex; align-items: center; gap: 8px; }
.log-title-icon { color: #8fb4ff; font-size: 13px; opacity: .9; }
.log-title h3 { margin: 0; font-size: 15px; color: #edf3ff; letter-spacing: .3px; }
.log-count { font-size: 11.5px; color: #8fa3c0; padding: 2px 8px; border-radius: 99px; background: rgba(255,255,255,.05); border: 1px solid var(--line); }
.log-legend { display: flex; align-items: center; gap: 10px; flex-wrap: nowrap; font-size: 11px; font-weight: 500; letter-spacing: .2px; overflow: hidden; flex: 0 0 auto; }
.legend-item { display: inline-flex; align-items: center; gap: 4px; color: var(--lv); opacity: .9; }
.legend-item i { width: 6px; height: 6px; border-radius: 50%; background: var(--lv); box-shadow: 0 0 6px var(--lv); }

.channel-tabs {
  display: flex; align-items: center; gap: 5px; overflow-x: auto; overflow-y: hidden; padding: 4px; margin-bottom: 10px; height: 42px; box-sizing: border-box;
  background: rgba(6,10,16,.55); border: 1px solid #1e2a3b; border-radius: 11px;
  scrollbar-width: thin;
}
.channel-tab {
  display: inline-flex; align-items: center; gap: 6px; flex: 0 0 auto;
  padding: 0 11px; height: 32px; border-radius: 8px; border: 1px solid transparent;
  background: transparent; color: #8d9bb0; font-size: 12px; font-weight: 500;
  white-space: nowrap; min-height: 0; box-sizing: border-box;
}
.channel-tab:hover { background: rgba(255,255,255,.05); color: #dbe6f7; border-color: transparent; }
.channel-tab .ch-dot { width: 6px; height: 6px; border-radius: 50%; background: currentColor; opacity: .9; }
.channel-tab .tab-count { font-size: 10.5px; padding: 1px 6px; border-radius: 99px; background: rgba(255,255,255,.06); color: inherit; opacity: .8; }
.channel-tab.active { border-color: var(--line); background: rgba(255,255,255,.07); color: #f2f6ff; }
.channel-tab.ch-system.active { color: #c4d0e2; border-color: rgba(154,166,184,.35); background: rgba(154,166,184,.12); }
.channel-tab.ch-video.active { color: #8bbdff; border-color: rgba(106,168,255,.38); background: rgba(106,168,255,.12); }
.channel-tab.ch-doc.active { color: #6fe3d6; border-color: rgba(84,214,200,.36); background: rgba(84,214,200,.11); }
.channel-tab.ch-quiz.active { color: #bfa6ff; border-color: rgba(169,139,255,.38); background: rgba(169,139,255,.12); }
.channel-tab.ch-hw.active { color: #ffc78b; border-color: rgba(255,184,107,.38); background: rgba(255,184,107,.12); }

/* 错误提示条：始终保留固定高度槽位，避免出现 ERROR/FATAL 时日志面板高度跳动 */
.log-alert-slot { height: 42px; margin-bottom: 8px; }
.log-alert { height: 100%; box-sizing: border-box; display: flex; align-items: center; gap: 9px; padding: 0 12px; border-radius: 10px;
  border: 1px solid rgba(255, 92, 108, .4); background: linear-gradient(90deg, rgba(255, 92, 108, .15), rgba(255, 92, 108, .06));
  color: #ffd7da; font-size: 12.5px; line-height: 1.45; overflow: hidden; }
.log-alert strong { color: #ff9aa5; font-weight: 650; }
.log-alert-icon { flex: 0 0 auto; width: 18px; height: 18px; border-radius: 50%; display: inline-flex; align-items: center; justify-content: center;
  background: rgba(255, 92, 108, .25); border: 1px solid rgba(255, 92, 108, .55); color: #ff9aa5; font-weight: 700; font-size: 12px; }

.log-wrap { position: relative; }
.log-scroll {
  background: #080c12; border: 1px solid #1b2637; border-radius: 11px;
  height: 360px; min-height: 360px; max-height: 360px; overflow-y: scroll; overflow-x: hidden; padding: 6px 0; scroll-behavior: smooth;
  scrollbar-gutter: stable; box-shadow: inset 0 1px 12px rgba(0,0,0,.35);
}
.log-scroll::-webkit-scrollbar-thumb { background: #26354b; }
.log-empty { min-height: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; color: #5c6e88; font-size: 12px; padding: 24px; text-align: center; }
.empty-dots { font-size: 20px; letter-spacing: 3px; opacity: .6; }

.log-row {
  display: grid; grid-template-columns: 58px 66px minmax(0, 1fr); gap: 10px;
  align-items: baseline; padding: 6px 12px 6px 10px; margin: 1px 6px;
  border-left: 2px solid var(--lv); border-radius: 0 8px 8px 0;
}
.log-row:hover { background: rgba(255,255,255,.028); }
.log-row .lv-badge {
  display: inline-flex; align-items: center; justify-content: center;
  padding: 2px 0; border-radius: 6px; font-size: 10px; font-weight: 700; letter-spacing: .4px;
  color: var(--lv); background: var(--lv-bg); border: 1px solid var(--lv-bd);
}
.log-time { color: #63758f; font-size: 11px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.log-msg { color: var(--lv); font-size: 12px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; overflow-wrap: anywhere; min-width: 0; }
.log-row.lv-fatal { background: linear-gradient(90deg, rgba(255,92,108,.09), transparent 65%); }
.log-row.lv-fatal .log-msg { font-weight: 600; }
.log-row.lv-error { background: linear-gradient(90deg, rgba(255,155,66,.055), transparent 65%); }
.log-row.lv-warn { background: linear-gradient(90deg, rgba(255,209,102,.045), transparent 65%); }


/* 等级配色：DEBUG 白 / INFO 蓝 / WARN 黄 / ERROR 橙 / FATAL 红 */
.lv-debug { --lv: #f1f5fb; --lv-bg: rgba(241,245,251,.08); --lv-bd: rgba(241,245,251,.22); }
.lv-info  { --lv: #6aa8ff; --lv-bg: rgba(106,168,255,.12); --lv-bd: rgba(106,168,255,.30); }
.lv-warn  { --lv: #ffd166; --lv-bg: rgba(255,209,102,.12); --lv-bd: rgba(255,209,102,.30); }
.lv-error { --lv: #ff9b42; --lv-bg: rgba(255,155,66,.12); --lv-bd: rgba(255,155,66,.32); }
.lv-fatal { --lv: #ff5c6c; --lv-bg: rgba(255,92,108,.14); --lv-bd: rgba(255,92,108,.38); }

.to-bottom {
  position: absolute; right: 14px; bottom: 12px; padding: 5px 11px;
  font-size: 11.5px; border-radius: 99px; color: #dbe6f7;
  background: rgba(24,34,52,.94); border: 1px solid #33455f;
  box-shadow: 0 6px 18px rgba(0,0,0,.35); min-height: 0;
}

/* ------------------------------------------------------------ 弹窗 ---- */
.modal { position: fixed; inset: 0; z-index: 60; background: rgba(4,7,12,.72); display: grid; place-items: center; padding: 16px; backdrop-filter: blur(4px); }
.modal .box { background: #141c29; border: 1px solid #2b3a52; border-radius: 16px; padding: 18px; min-width: 320px; max-width: min(92vw, 640px); max-height: 88dvh; overflow: auto; box-shadow: 0 22px 60px rgba(0,0,0,.45); }
.modal h3 { color: #edf3ff; margin-bottom: 10px; }
.modal img { display: block; margin: 8px 0; background: #fff; max-width: 720px; border-radius: 8px; }
.row { display: flex; gap: 8px; }
.tip { color: #8b9ab0; font-size: 12px; line-height: 1.65; }

/* 需要手动播放的视频清单 */
.manual ul { list-style: none; padding: 0; margin: 10px 0 0; max-height: 46dvh; overflow: auto; }
.manual li { border: 1px solid var(--line); border-radius: 10px; padding: 10px 12px; margin-bottom: 8px; background: #0f141c; }
.manual .m-title { font-size: 13px; font-weight: 600; word-break: break-all; }
.manual .m-meta { font-size: 12px; color: var(--muted); margin-top: 3px; }
.manual .m-reason { font-size: 11.5px; color: #8b98ab; margin-top: 4px; word-break: break-word; }

/* ------------------------------------------------------------ 响应式 ---- */
@media (max-width: 900px) {
  .lanes { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 720px) {
  .task-head { padding: 12px; gap: 8px; height: auto; min-height: 0; flex-wrap: wrap; align-items: stretch; overflow: visible; }
  .task-heading { width: 100%; height: auto; overflow: visible; }
  .task-title { font-size: 17px; line-height: 24px; margin: 4px 0 6px; flex-wrap: wrap; white-space: normal; gap: 6px 8px; word-break: break-word; }
  .task-meta { flex-wrap: wrap; height: auto; min-height: 24px; overflow: visible; row-gap: 6px; }
  .ws-pill, .queueTag { max-width: 100%; }
  .task-actions { margin-left: 0; width: 100%; gap: 8px; justify-content: flex-start; flex-wrap: wrap; }
  .backBtn, .stopBtn { padding: 6px 10px; font-size: 12px; }
  .log-panel { padding: 11px; border-radius: 14px; width: 100%; max-width: 100%; min-width: 0; }
  .log-head { height: auto; min-height: 28px; margin-bottom: 10px; flex-wrap: wrap; overflow: visible; gap: 6px 10px; }
  .log-title { flex-wrap: wrap; min-width: 0; }
  .log-legend { gap: 8px; font-size: 10px; flex-wrap: wrap; }
  .channel-tabs { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px; height: auto; margin-bottom: 8px; overflow: visible; }
  .channel-tab { width: 100%; min-width: 0; padding: 0 6px; height: 34px; font-size: 11.5px; justify-content: center; white-space: normal; text-align: center; }
  .log-wrap { width: 100%; max-width: 100%; min-width: 0; }
  .log-scroll { width: 100%; max-width: 100%; height: 300px; min-height: 300px; max-height: 300px; overflow-x: hidden; }
  .log-alert-slot { height: auto; min-height: 42px; }
  .log-alert { height: auto; min-height: 100%; font-size: 11.5px; padding: 8px 10px; align-items: flex-start; overflow: visible; overflow-wrap: anywhere; }
  .log-alert-icon { margin-top: 1px; }
  .log-row { grid-template-columns: 52px minmax(0, 1fr); gap: 4px 8px; padding: 7px 8px 7px 7px; margin: 1px 3px; max-width: calc(100% - 6px); box-sizing: border-box; }
  .log-row .log-time { grid-column: 2; grid-row: 1; font-size: 10.5px; }
  .log-row .log-msg { grid-column: 1 / -1; font-size: 12px; overflow-wrap: anywhere; word-break: break-word; }
  .notice { overflow-wrap: anywhere; }
  .modal { padding: 10px; }
  .modal .box { min-width: 0; width: 100%; max-width: calc(100vw - 20px); max-height: 88dvh; box-sizing: border-box; overflow-wrap: anywhere; }
  .modal img { max-width: 100%; }
  .row { flex-wrap: wrap; gap: 8px; }
  .row input { flex: 1 1 150px; }
  .row button { flex: 1 1 auto; }
  .manual .m-title, .manual .m-meta, .manual .m-reason { overflow-wrap: anywhere; word-break: break-word; }
}
@media (max-width: 560px) {
  .lanes { grid-template-columns: 1fr; }
  .log-scroll { height: 260px; min-height: 260px; max-height: 260px; }
}
</style>
