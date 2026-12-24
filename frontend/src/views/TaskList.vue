<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { api, type Task } from "../api";
import { connectUser } from "../ws";
import { statusClass, statusText } from "../status";

const emits = defineEmits<{ (e: "open", id: number): void }>();
const tasks = ref<Task[]>([]);
const account = ref("");
const quota = ref<{ quota: number; active: number }>({ quota: 0, active: 0 });
const error = ref("");

/** 状态中文名 + 颜色：运行中(绿) 失败(红) 完成(蓝) 中断(黄) 排队(灰) */
const STATUS: Record<string, { text: string; cls: string }> = {
  RUNNING: { text: "运行中", cls: "run" },
  PENDING: { text: "排队中", cls: "wait" },
  DONE: { text: "完成", cls: "done" },
  FAILED: { text: "失败", cls: "fail" },
  STOPPED: { text: "中断", cls: "stop" },
};
function statusOf(s: string) {
  return STATUS[(s || "").toUpperCase()] || { text: s || "未知", cls: "wait" };
}

const PAGE_SIZE = 10;
const page = ref(1);
const pageCount = computed(() => Math.max(1, Math.ceil(tasks.value.length / PAGE_SIZE)));
const paged = computed(() =>
  tasks.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE),
);
watch(pageCount, (n) => { if (page.value > n) page.value = n; });

function prevPage() { if (page.value > 1) page.value--; }
function nextPage() { if (page.value < pageCount.value) page.value++; }

async function refresh() {
  try {
    tasks.value = await api.tasks();
    quota.value = await api.quota();
  } catch (e: any) { error.value = e.message; }
}

async function create() {
  error.value = "";
  // 后端按「上次保存的配置」建任务；body 必须是对象，传字符串会被当成 TextNode
  try { await api.create({}); page.value = 1; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function remove(id: number) {
  if (!confirm(`从我的任务列表删除任务 #${id}？（管理员端仍会保留，直到管理员也删除后才彻底清除）`)) return;
  try { await api.deleteTask(id); await refresh(); } catch (e: any) { error.value = e.message; }
}

async function removeIdle() {
  if (!confirm("从我的任务列表删除所有已结束任务记录？（管理员端仍保留，直到管理员也删除后才彻底清除）")) return;
  try { await api.deleteIdleTasks(); await refresh(); } catch (e: any) { error.value = e.message; }
}

async function stop(id: number) {
  try { await api.stop(id); await refresh(); } catch (e: any) { error.value = e.message; }
}

let timer: number | undefined;
let closeWs: (() => void) | null = null;
onMounted(() => {
  refresh();
  closeWs = connectUser(() => refresh(), (st: string) => { if (st === "open") refresh(); });      // 实时：任务状态一变就刷新
  // 纯 WebSocket：状态变化由 /ws/user 推送，不再轮询
});
onBeforeUnmount(() => { if (timer) window.clearInterval(timer); closeWs?.(); });
</script>

<template>
  <section>
    <h2>新建任务</h2>
    <p class="tip">
      任务使用你在「配置」页保存的那份配置（含你自己的 AI Key）。
      并发 <strong>{{ quota.active }}/{{ quota.quota }}</strong>（达到上限时需要等前面的任务结束）
    </p>
    <div class="form">
      <input v-model="account" placeholder="备注（可留空）" />
      <button class="primary" @click="create">开始执行</button>
      <button class="danger" @click="removeIdle">清理已结束记录</button>
      <p v-if="error" class="err">{{ error }}</p>
    </div>

    <h2>我的任务</h2>
    <table class="as-cards">
      <thead><tr><th>ID</th><th>备注</th><th>状态</th><th>代理</th><th>创建</th><th></th></tr></thead>
      <tbody>
        <tr v-for="t in paged" :key="t.id">
          <td data-label="ID">#{{ t.id }}</td>
          <td data-label="备注">{{ t.account || "-" }}</td>
          <td data-label="状态">
            <span class="badge" :class="statusOf(t.status).cls">
              <i v-if="t.status === 'RUNNING'" class="dot" />
              {{ statusOf(t.status).text }}
            </span>
            <span v-if="t.queuePos" class="queue">队列第 {{ t.queuePos }} 位</span>
            <span v-if="t.priorityChangedAt" class="queue adj">序号已被调整</span>
          </td>
          <td data-label="代理" class="mono">{{ t.proxy || "-" }}</td>
          <td data-label="创建" class="mono">{{ t.createdAt }}</td>
          <td data-label="">
            <button @click="emits('open', t.id)">详情</button>
            <button
              v-if="t.status === 'RUNNING' || t.status === 'PENDING'"
              @click="stop(t.id)">停止</button>
            <button class="danger mini" @click="remove(t.id)">删除</button>
          </td>
        </tr>
        <tr v-if="!tasks.length"><td colspan="6" class="hint empty">还没有任务，去「开始刷课」建一个吧</td></tr>
      </tbody>
    </table>

    <div v-if="tasks.length" class="pager">
      <span class="total">共 {{ tasks.length }} 条</span>
      <button class="ghost" :disabled="page <= 1" @click="prevPage">上一页</button>
      <span class="pnum">{{ page }} / {{ pageCount }}</span>
      <button class="ghost" :disabled="page >= pageCount" @click="nextPage">下一页</button>
    </div>
  </section>
</template>

<style scoped>
.form { display: flex; gap: 8px; align-items: center; margin-bottom: 24px; }
.err { color: #ff6b6b; font-size: 12px; }
.danger { border-color: #7a2c2c; color: #ff9a9a; font-size: 12px; }
.tip { color: #8b97a9; font-size: 13px; }
.queue { display: inline-block; margin-left: 6px; font-size: 11px; padding: 1px 6px;
         border-radius: 8px; background: #1e2a3d; color: #8fb4ff; }
.queue.adj { background: #3a2f1a; color: #ffcf70; }
.empty { color: var(--muted); }

/* 状态徽标：运行中绿 / 失败红 / 完成蓝 / 中断黄 / 排队灰 */
.badge {
  display: inline-flex; align-items: center; gap: 5px;
  padding: 2px 9px; border-radius: 20px;
  font-size: 12px; line-height: 1.6; white-space: nowrap;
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

/* 分页 */
.pager {
  display: flex; align-items: center; justify-content: center; gap: 10px;
  margin-top: 16px; font-size: 13px;
}
.pager .total { color: var(--muted); margin-right: 4px; }
.pager .pnum { color: var(--muted); min-width: 60px; text-align: center; }
.pager button:disabled { opacity: .4; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  .form { flex-direction: column; align-items: stretch; gap: 10px; }
  .form input { width: 100%; }
  .tip { font-size: 12.5px; line-height: 1.6; }
  td[data-label="状态"] { flex-wrap: wrap; gap: 6px; }
  td[data-label="状态"] .queue { margin-left: 0; }
  td[data-label=""] { gap: 8px; }
  td[data-label=""] > button { min-height: 40px; }
  .pager { gap: 8px; font-size: 12.5px; }
  .pager button { min-height: 40px; padding: 0 14px; }
}
</style>
