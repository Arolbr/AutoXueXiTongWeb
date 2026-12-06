<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { api } from "../api";
import { connectTask, type WsState } from "../ws";
import LaneCard from "../components/LaneCard.vue";

const props = defineProps<{ taskId: number; admin?: boolean }>();
const nameMap: Record<string, string> = { video: "视频", doc: "文档", quiz: "章节测验", hw: "作业" };
const lanes = reactive<Record<string, any>>({});
const logs = ref<string[]>([]);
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
    logs.value = [...logs.value.slice(-499), `[${evt.level}] ${evt.msg}`];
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
    logs.value = [...logs.value.slice(-499), `== 任务结束：${evt.status} ==`];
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
    // 日志：按 seq 顺序整体重建（保证两端看到的一样、且不重复）
  const rebuilt: string[] = [];
  for (const e of evts as any[]) {
    let obj: any;
    try { obj = JSON.parse(e.payload); } catch { continue; }
    if (obj.type === "log") {
      rebuilt.push(`[${obj.level}] ${obj.msg}`);
    } else if (obj.type === "task") {
      rebuilt.push(`== 任务结束：${obj.status} ==`);
    } else {
      // 非日志事件：只在第一次见到时应用（lane/captcha/scan/status 等）
      const seq = Number(e.seq || 0);
      if (!seq || !seenSeq.has(seq)) {
        if (seq) seenSeq.add(seq);
        apply(obj, false);
      }
    }
  }
  if (rebuilt.length) logs.value = rebuilt.slice(-500);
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
onBeforeUnmount(() => {  close?.(); });

// 日志自动滚到底：新日志来了就不再手动拖
const logBox = ref<HTMLElement | null>(null);
watch(
  () => logs.value.length,
  async () => {
    await nextTick();
    const el = logBox.value;
    if (el) el.scrollTop = el.scrollHeight;
  },
);
</script>

<template>
  <section>
    <h2>
      任务 #{{ taskId }}
      <span class="badge" :class="statusInfo.cls">
        <i v-if="status === 'RUNNING'" class="dot" />{{ statusInfo.text }}
      </span>
      <span class="wsdot" :class="wsState"
          :title="wsState === 'open' ? '实时连接正常' : wsState === 'connecting' ? '正在连接…'
                 : wsState === 'denied' ? '连接被拒绝' : '连接断开'"></span>
    <button v-if="status === 'RUNNING' || status === 'PENDING'" class="stopBtn" @click="stopTask">停止任务</button>
    <span v-if="wsState === 'denied' || wsState === 'closed'" class="warnTag">实时连接已断开，点此重连</span>
    <span v-if="queueInfo" class="queueTag">{{ queueInfo }}</span>
    </h2>
    <div class="lanes">
      <LaneCard v-for="k in ['video','doc','quiz','hw']" :key="k"
        :name="nameMap[k]" :title="lanes[k]?.title || ''" :ratio="lanes[k]?.ratio || 0"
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

    <h3>日志</h3>
    <pre class="log mono" ref="logBox">{{ logs.join("\n") }}</pre>
  </section>
</template>

<style scoped>
.lanes { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; }
.modal { position: fixed; inset: 0; background: rgba(0,0,0,.6); display: grid; place-items: center; }
.modal .box { background: #141a24; border: 1px solid #2b3240; border-radius: 10px; padding: 16px; min-width: 320px; }
.modal img { display: block; margin: 8px 0; background: #fff; max-width: 720px; border-radius: 6px; }
.row { display: flex; gap: 8px; }
.notice { color: #7fd18b; font-size: 12px; margin: 8px 0; }
.wsdot { display: inline-block; width: 9px; height: 9px; border-radius: 50%; margin-left: 10px;
         background: #8b97a9; vertical-align: middle; }
.wsdot.open { background: #46c07a; box-shadow: 0 0 8px rgba(70,192,122,.7); }
.wsdot.connecting { background: #e8a33d; animation: blink 1s infinite; }
.wsdot.closed { background: #ef5b6b; }
.warnTag { margin-left: 10px; font-size: 12px; color: #ff9a9a; cursor: pointer; }
@keyframes blink { 0%,100% { opacity: 1 } 50% { opacity: .3 } }
.stopBtn { margin-left: 12px; font-size: 12px; padding: 4px 12px;
            border-color: #7a2c2c; color: #ff9a9a; }
.stopBtn:hover { background: #3a1f1f; }
.queueTag { margin-left: 10px; font-size: 12px; padding: 2px 10px; border-radius: 10px;
            background: #1e2a3d; color: #8fb4ff; }
.tip { color: #7f8b9e; font-size: 12px; }
.log { background: #0b0e13; border: 1px solid #1d2430; border-radius: 8px; padding: 10px;
       height: 320px; overflow: auto; white-space: pre-wrap; }

/* 需要手动播放的视频清单 */
.manual { max-width: 520px; }
.manual ul { list-style: none; padding: 0; margin: 10px 0 0; max-height: 46dvh; overflow: auto; }
.manual li {
  border: 1px solid var(--line); border-radius: 10px;
  padding: 10px 12px; margin-bottom: 8px; background: #0f141c;
}
.manual .m-title { font-size: 13px; font-weight: 600; word-break: break-all; }
.manual .m-meta { font-size: 12px; color: var(--muted); margin-top: 3px; }
.manual .m-reason { font-size: 11.5px; color: #8b98ab; margin-top: 4px; word-break: break-word; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  h2 { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }

/* 状态徽标（与任务列表一致：运行中绿 / 失败红 / 完成蓝 / 中断黄 / 排队灰） */
.badge {
  display: inline-flex; align-items: center; gap: 5px;
  padding: 2px 9px; border-radius: 20px;
  font-size: 12.5px; font-weight: 500; white-space: nowrap;
  border: 1px solid transparent;
}
.badge .dot {
  width: 6px; height: 6px; border-radius: 50%; background: currentColor;
  animation: pulse 1.1s ease-in-out infinite;
}
@keyframes pulse { 0%, 100% { opacity: 1; transform: scale(1); } 50% { opacity: .35; transform: scale(.75); } }
.badge.run  { color: #3ddc84; background: rgba(61,220,132,.14); border-color: rgba(61,220,132,.34); }
.badge.fail { color: #ff6b6b; background: rgba(255,107,107,.14); border-color: rgba(255,107,107,.34); }
.badge.done { color: #6aa8ff; background: rgba(106,168,255,.14); border-color: rgba(106,168,255,.34); }
.badge.stop { color: #ffc43d; background: rgba(255,196,61,.14); border-color: rgba(255,196,61,.34); }
.badge.wait { color: #9aa6b8; background: rgba(154,166,184,.12); border-color: rgba(154,166,184,.26); }
  h2 small { font-size: 12px; }
  .queueTag { margin-left: 0; }

  .lanes { grid-template-columns: repeat(2, 1fr); gap: 8px; }

  .modal { padding: 16px; }
  .modal .box { min-width: 0; width: 100%; max-width: 430px; max-height: 86dvh; overflow: auto; }
  .modal img { max-width: 100%; }
  .row { flex-wrap: wrap; gap: 8px; }
  .row input { flex: 1 1 150px; }
  .row button { flex: 1 1 auto; }

  .log { height: 240px; font-size: 12px; }
}

@media (max-width: 380px) {
  .lanes { grid-template-columns: 1fr; }
}

@media (max-width: 900px) {
  .lanes { grid-template-columns: repeat(2, 1fr) !important; }
}
@media (max-width: 560px) {
  .lanes { grid-template-columns: 1fr !important; }
  .log { height: 220px; }
}
</style>
