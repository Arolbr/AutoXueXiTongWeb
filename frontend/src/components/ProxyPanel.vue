<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { api } from "../api";

const users = ref<any[]>([]);
const userId = ref<number | null>(null);
const courses = ref<any[]>([]);
const picked = ref<string[]>([]);
const progress = ref<Record<string, any>>({});
const busy = ref(false);
const scanning = ref(false);
const scanText = ref("");
const msg = ref("");
const flags = ref({ video: true, document: true, quiz: false, homework: false });

const user = computed(() => users.value.find((u) => u.id === userId.value) || null);
const aiReady = computed(() => !!user.value?.aiConfigured);
const pickedCount = computed(() => picked.value.length);

onMounted(async () => {
  try {
    users.value = await api.adminUsers();
  } catch (e: any) {
    msg.value = e.message;
  }
});

function toggle(key: string) {
  const i = picked.value.indexOf(key);
  if (i >= 0) picked.value.splice(i, 1);
  else picked.value.push(key);
}

async function loadCourses() {
  if (!userId.value) { msg.value = "先选一个用户"; return; }
  busy.value = true;
  msg.value = "读取课程中…";
  picked.value = [];
  progress.value = {};
  try {
    courses.value = await api.adminUserCourses(userId.value);
    msg.value = `读到 ${courses.value.length} 门课`;
  } catch (e: any) {
    msg.value = "读取失败：" + e.message;
    courses.value = [];
  } finally {
    busy.value = false;
  }
}

function left(arr: any[]): number {
  return arr && arr[1] > 0 ? arr[1] : 0;
}

function hasTodo(r: any): boolean {
  if (!r || !r.ok) return false;
  return left(r.video) + left(r.document) + left(r.audio) + left(r.other) > 0;
}

function progText(c: any): string {
  const r = progress.value[c.key];
  if (!r) return "";
  if (!r.ok) return r.error || "读取失败";
  const parts: string[] = [];
  const add = (label: string, arr: any[]) => {
    if (!arr || !arr[0]) return;
    parts.push(`${label} 剩 ${arr[1]}/${arr[0]}`);
  };
  add("视频", r.video); add("文档", r.document); add("音频", r.audio); add("其他", r.other);
  return parts.length ? parts.join(" · ") : "已全部完成";
}

async function checkOne(c: any) {
  if (!userId.value) return;
  progress.value[c.key] = { ok: true, pending: true };
  try {
    progress.value[c.key] = await api.adminProgress(userId.value, c.key);
  } catch (e: any) {
    progress.value[c.key] = { ok: false, error: e.message };
  }
}

async function scanAll() {
  if (!userId.value) { msg.value = "先选一个用户"; return; }
  if (!courses.value.length) { msg.value = "先读取课程"; return; }
  scanning.value = true;
  picked.value = [];
  let i = 0;
  for (const c of courses.value) {
    i++;
    scanText.value = `扫描 ${i}/${courses.value.length}`;
    try {
      const r = await api.adminProgress(userId.value, c.key);
      progress.value[c.key] = r;
      if (hasTodo(r)) picked.value.push(c.key);
    } catch (e: any) {
      progress.value[c.key] = { ok: false, error: e.message };
    }
  }
  scanning.value = false;
  scanText.value = "";
  msg.value = `扫描完成：${picked.value.length}/${courses.value.length} 门还有任务，已自动勾选`;
}

async function start() {
  if (!userId.value) { msg.value = "先选一个用户"; return; }
  if (!picked.value.length) { msg.value = "至少选一门课"; return; }
  const f = flags.value;
  if (!f.video && !f.document && !f.quiz && !f.homework) { msg.value = "至少选一个板块"; return; }
  busy.value = true;
  msg.value = "创建中…";
  try {
    const t = await api.adminCreateForUser(userId.value, {
      courseIds: picked.value,
      do_video: f.video, do_document: f.document,
      do_quiz: f.quiz, do_homework: f.homework
    });
    msg.value = `已创建任务 #${t.id}（${user.value?.name || ""}）`;
  } catch (e: any) {
    msg.value = e.message;
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="panel">
    <div class="head">
      <div>
        <div class="title">代学生开任务</div>
        <div class="sub">用他自己的 Cookie 和配置；没配 AI Key 只能开视频/文档</div>
      </div>
      <span class="pill" :class="aiReady ? 'on' : 'off'">
        {{ aiReady ? "AI 已配置" : "未配 AI" }}
      </span>
    </div>

    <div class="row">
      <select v-model.number="userId" class="sel">
        <option :value="null">选择用户…</option>
        <option v-for="u in users" :key="u.id" :value="u.id">
          {{ u.name || u.account }} · {{ u.account }}
        </option>
      </select>
      <button :disabled="busy || !userId" @click="loadCourses">读取课程</button>
      <button class="primary" :disabled="scanning || !courses.length" @click="scanAll">
        {{ scanning ? scanText : "扫描并勾选未完成" }}
      </button>
    </div>

    <div class="mods">
      <button class="chip" :class="{ on: flags.video }" @click="flags.video = !flags.video">视频</button>
      <button class="chip" :class="{ on: flags.document }" @click="flags.document = !flags.document">文档</button>
      <button class="chip" :class="{ on: flags.quiz, dis: !aiReady }"
              :disabled="!aiReady" @click="flags.quiz = !flags.quiz">章节测验</button>
      <button class="chip" :class="{ on: flags.homework, dis: !aiReady }"
              :disabled="!aiReady" @click="flags.homework = !flags.homework">作业</button>
    </div>

    <div v-if="courses.length" class="list">
      <div v-for="c in courses" :key="c.key" class="item" :class="{ on: picked.includes(c.key) }"
           @click="toggle(c.key)">
        <span class="box" :class="{ on: picked.includes(c.key) }"></span>
        <span class="name">{{ c.title }}</span>
        <span class="prog" v-if="progress[c.key]?.pending">读取中…</span>
        <span class="prog" v-else-if="progress[c.key]" :class="{ done: !hasTodo(progress[c.key]) }">
          {{ progText(c) }}
        </span>
        <button class="mini" @click.stop="checkOne(c)">查进度</button>
      </div>
    </div>
    <p v-else class="empty">先选用户并「读取课程」</p>

    <div class="foot">
      <span class="count">已选 {{ pickedCount }} 门</span>
      <span class="msg">{{ msg }}</span>
      <button class="primary" :disabled="busy || !pickedCount" @click="start">代他开始执行</button>
    </div>
  </div>
</template>

<style scoped>
.panel { border: 1px solid var(--line); border-radius: 16px; background: linear-gradient(180deg,#141a25,#101620); padding: 16px; margin-bottom: 18px; }
.head { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 14px; }
.title { font-size: 15px; font-weight: 600; }
.sub { color: var(--muted); font-size: 12px; margin-top: 4px; }
.pill { margin-left: auto; font-size: 12px; padding: 3px 10px; border-radius: 999px; white-space: nowrap; }
.pill.on { background: rgba(70,192,122,.15); color: #6ddc9a; border: 1px solid rgba(70,192,122,.35); }
.pill.off { background: rgba(232,163,61,.13); color: #e8a33d; border: 1px solid rgba(232,163,61,.3); }

.row { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
.sel { flex: 1 1 240px; min-width: 0; }

.mods { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
.chip { padding: 8px 14px; border-radius: 999px; background: #161d27; border: 1px solid var(--line); font-size: 13px; }
.chip.on { background: linear-gradient(135deg,#2f6fed,#8163ff); border-color: transparent; color: #fff; }
.chip.dis { opacity: .45; }

.list { max-height: 320px; overflow: auto; border: 1px solid var(--line); border-radius: 12px; background: #0e141c; }
.item { display: flex; align-items: center; gap: 10px; padding: 10px 12px; cursor: pointer; border-bottom: 1px solid rgba(255,255,255,.04); }
.item:last-child { border-bottom: none; }
.item:hover { background: rgba(255,255,255,.03); }
.item.on { background: rgba(79,124,247,.12); }
.box { width: 16px; height: 16px; border-radius: 5px; border: 1px solid #3a465c; flex: 0 0 auto; }
.box.on { background: linear-gradient(135deg,#4f7cf7,#8163ff); border-color: transparent; position: relative; }
.box.on::after { content: "✓"; position: absolute; inset: 0; font-size: 11px; color: #fff; display: grid; place-items: center; }
.name { flex: 1; font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.prog { font-size: 11px; color: #8fb4ff; white-space: nowrap; }
.prog.done { color: #6ddc9a; }
.mini { font-size: 11px; padding: 4px 8px; border-radius: 8px; background: #1a2230; border: 1px solid var(--line); }
.empty { color: var(--muted); font-size: 13px; text-align: center; padding: 18px 0; }

.foot { display: flex; align-items: center; gap: 12px; margin-top: 14px; flex-wrap: wrap; }
.count { font-size: 13px; color: #9fb0c8; }
.msg { flex: 1; font-size: 12px; color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

@media (max-width: 900px) {
  .sel { flex: 1 1 100%; }
  .row button { flex: 1 1 auto; }
  .list { max-height: 45vh; }
  .item { flex-wrap: wrap; }
  .prog { width: 100%; padding-left: 26px; }
  .foot { position: sticky; bottom: 0; background: linear-gradient(180deg, transparent, #0e141c 30%); padding-top: 10px; }
  .foot .primary { width: 100%; padding: 12px; }
}
</style>
