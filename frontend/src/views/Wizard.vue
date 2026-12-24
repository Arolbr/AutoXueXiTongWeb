<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { api } from "../api";

const emits = defineEmits<{ (e: "started", id: number): void; (e: "open-advanced"): void }>();

const step = ref(1);
const allCourses = ref<{ key: string; title: string }[]>([]);
const picked = ref<string[]>([]);
const keyword = ref("");
const page = ref(1);
const PAGE_SIZE = 9;

// 默认只勾选「视频」，文档/章节测验/作业由用户按本次额度自行勾选（避免只兑换了视频板块额度却默认带上文档）
const flags = reactive({ video: true, document: false, quiz: false, homework: false });
const banned = ref<string[]>([]);            // 管理员禁用的板块
const isBanned = (m: string) => banned.value.includes(m);
const busy = ref(false);
const error = ref("");

const aiConfigured = ref(false);

const filtered = computed(() => {
  const k = keyword.value.trim().toLowerCase();
  if (!k) return allCourses.value;
  return allCourses.value.filter((c) => c.title.toLowerCase().includes(k) || c.key.includes(k));
});
const pageCount = computed(() => Math.max(1, Math.ceil(filtered.value.length / PAGE_SIZE)));
const paged = computed(() => filtered.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE));

function go(p: number) {
  page.value = Math.min(Math.max(1, p), pageCount.value);
}

function toggle(key: string) {
  const i = picked.value.indexOf(key);
  if (i >= 0) picked.value.splice(i, 1);
  else picked.value.push(key);
}

function selectPage() {
  const keys = paged.value.map((c) => c.key);
  const allIn = keys.every((k) => picked.value.includes(k));
  if (allIn) picked.value = picked.value.filter((k) => !keys.includes(k));
  else keys.forEach((k) => { if (!picked.value.includes(k)) picked.value.push(k); });
}

async function loadCourses() {
  busy.value = true;
  error.value = "";
  try {
    allCourses.value = await api.courses();
    page.value = 1;
    // 课程列表可能已按 courseId 去重，或用户课程发生变化：把上次保存的选择过滤到当前可见课程并去重，
    // 避免出现“只看到一门课但已选 2 门”的幽灵选择。
    const valid = new Set(allCourses.value.map((c) => c.key));
    picked.value = [...new Set(picked.value)].filter((k) => valid.has(k));
  } catch (e: any) {
    error.value = "课程读取失败：" + e.message;
  } finally {
    busy.value = false;
  }
}

async function loadConfig() {
  try {
    const c = await api.config();
    aiConfigured.value = !!c.aiConfigured;
    // 管理员封禁的板块：直接置灰，别让用户勾了再被 403 打回来
    banned.value = String(c.banFlags || "").split(",").map((s) => s.trim()).filter(Boolean);
    if (c.config?.do_quiz) flags.quiz = true;
    if (c.config?.do_homework) flags.homework = true;
    // 课程选择不继承历史配置：每次登录/进入向导都从空选择开始，由用户重新勾选本次要刷的课程
    picked.value = [];
    if (isBanned("video")) flags.video = false;
    if (isBanned("document")) flags.document = false;
    if (isBanned("quiz")) flags.quiz = false;
    if (isBanned("homework")) flags.homework = false;
  } catch { /* 未配置过就算了 */ }
}

async function next() {
  error.value = "";
  if (step.value === 1) {
    if (picked.value.length === 0) { error.value = "请至少选择一门课程"; return; }
    step.value = 2;
    return;
  }
  if (step.value === 2) {
    if (!flags.video && !flags.document && !flags.quiz && !flags.homework) {
      error.value = "请至少选择要刷的板块"; return;
    }
    if ((flags.quiz || flags.homework) && !aiConfigured.value) {
      error.value = "章节测验 / 作业需要 AI，请先到「高级」页面配置并校验 API Key";
      return;
    }
    await start();
  }
}

function goAdvanced() {
  emits("open-advanced");
}

async function start() {
  busy.value = true;
  error.value = "";
  try {
    const t = await api.create({
      courseIds: picked.value,
      do_video: flags.video,
      do_document: flags.document,
      do_quiz: flags.quiz,
      do_homework: flags.homework
    });
    emits("started", t.id);
  } catch (e: any) {
    error.value = e.message;
  } finally {
    busy.value = false;
  }
}

onMounted(async () => { await loadConfig(); await loadCourses(); });
</script>

<template>
  <section class="wizard">
    <ol class="steps">
      <li :class="{ on: step === 1 }">1 选择课程</li>
      <li :class="{ on: step === 2 }">2 选择板块</li>
      <li :class="{ on: step === 3 }">3 开始</li>
    </ol>

    <div v-if="step === 1" class="card">
      <div class="head">
        <h2>你要刷哪些课？</h2>
        <span class="pickedCount">已选 {{ picked.length }} / {{ allCourses.length }}</span>
      </div>

      <div class="toolbar">
        <input v-model="keyword" placeholder="搜索课程名 / ID" @input="page = 1" />
        <button @click="selectPage">全选本页</button>
        <button @click="loadCourses" :disabled="busy">刷新</button>
      </div>

      <div class="courses">
        <label v-for="c in paged" :key="c.key" class="course" :class="{ picked: picked.includes(c.key) }">
          <input type="checkbox" :checked="picked.includes(c.key)" @change="toggle(c.key)" />
          <span class="t">{{ c.title }}</span>
          <span class="k mono">{{ c.key }}</span>
        </label>
        <p v-if="!paged.length && !busy" class="hint">
          {{ allCourses.length ? "没有匹配的课程" : "没有读到课程，试着刷新一下" }}
        </p>
      </div>

      <div class="pager" v-if="pageCount > 1">
        <button :disabled="page <= 1" @click="go(1)">«</button>
        <button :disabled="page <= 1" @click="go(page - 1)">上一页</button>
        <span class="pn">{{ page }} / {{ pageCount }}</span>
        <button :disabled="page >= pageCount" @click="go(page + 1)">下一页</button>
        <button :disabled="page >= pageCount" @click="go(pageCount)">»</button>
      </div>

      <div class="bar">
        <button class="primary" @click="next">下一步</button>
      </div>
    </div>

    <div v-else-if="step === 2" class="card">
      <h2>要刷哪些板块？</h2>
      <div class="switches">
        <label class="sw" :class="{ banned: isBanned('video') }">
          <input type="checkbox" v-model="flags.video" :disabled="isBanned('video')" />
          <span>视频</span>
          <em v-if="isBanned('video')" class="banTag">已被管理员禁用</em>
        </label>
        <label class="sw" :class="{ banned: isBanned('document') }">
          <input type="checkbox" v-model="flags.document" :disabled="isBanned('document')" />
          <span>文档 / 音频</span>
          <em v-if="isBanned('document')" class="banTag">已被管理员禁用</em>
        </label>
        <label class="sw" :class="{ banned: isBanned('quiz') }">
          <input type="checkbox" v-model="flags.quiz" :disabled="isBanned('quiz')" />
          <span>章节测验</span>
          <em v-if="isBanned('quiz')" class="banTag">已被管理员禁用</em>
        </label>
        <label class="sw" :class="{ banned: isBanned('homework') }">
          <input type="checkbox" v-model="flags.homework" :disabled="isBanned('homework')" />
          <span>作业</span>
          <em v-if="isBanned('homework')" class="banTag">已被管理员禁用</em>
        </label>
      </div>
      <p class="hint" v-if="banned.length">
        有 {{ banned.length }} 个板块已被管理员禁用，取消勾选后才能继续（服务器也会二次校验）。
      </p>
      <p class="hint" v-if="flags.quiz || flags.homework">
        <template v-if="aiConfigured">章节测验 / 作业需要 AI 答题，已检测到你的 API Key 已配置（可在「高级」页面修改）。</template>
        <template v-else>
          章节测验 / 作业需要 AI 答题，请先到「高级」页面配置 API Key。
          <button type="button" class="linkBtn" @click="goAdvanced">去高级设置配置</button>
        </template>
      </p>
      <div class="bar">
        <button @click="step = 1">上一步</button>
        <button class="primary" @click="next" :disabled="busy">开始执行</button>
      </div>
    </div>

    <p v-if="error" class="err">{{ error }}</p>

  </section>
</template>

<style scoped>
.wizard { max-width: 900px; }
.steps { display: flex; gap: 10px; list-style: none; padding: 0; margin: 0 0 16px; }
.steps li { padding: 6px 14px; border-radius: 999px; background: #161c27; color: #7f8b9e; font-size: 13px; }
.steps li.on { background: linear-gradient(135deg, #4f7cf7, #8163ff); color: #fff; }
.card { background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 20px; }
.head { display: flex; align-items: baseline; justify-content: space-between; }
.head h2 { margin: 0 0 12px; }
.pickedCount { color: var(--muted); font-size: 12px; }
.toolbar { display: flex; gap: 8px; margin-bottom: 14px; }
.toolbar input { flex: 1; }
.courses { display: grid; grid-template-columns: repeat(auto-fill, minmax(260px, 1fr)); gap: 10px; }
.course {
  display: flex; gap: 10px; align-items: center; padding: 10px 12px;
  border: 1px solid var(--line); border-radius: 12px; cursor: pointer; transition: .15s;
  background: #11161f;
}
.course:hover { border-color: #33415a; }
.course.picked { border-color: var(--brand); background: #16203a; }
.course .t { flex: 1; font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.course .k { color: #66707f; }
.pager { display: flex; gap: 8px; align-items: center; justify-content: center; margin-top: 14px; }
.pager button { padding: 6px 12px; font-size: 13px; }
.pn { color: var(--muted); font-size: 13px; min-width: 60px; text-align: center; }
.switches { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; margin: 14px 0; }
.sw { display: flex; gap: 10px; align-items: center; padding: 12px; border: 1px solid var(--line); border-radius: 12px; }
.sw span { flex: 0 0 auto; }
.sw.banned { opacity: .55; border-style: dashed; cursor: not-allowed; }
.sw.banned span { text-decoration: line-through; }
.banTag { margin-left: auto; font-style: normal; font-size: 11px; color: #ff9a9a; white-space: nowrap; }
.bar { display: flex; gap: 10px; justify-content: flex-end; margin-top: 12px; }
.hint { color: var(--muted); font-size: 12px; }
.err { color: #ffb4bd; font-size: 13px; }
.linkBtn {
  padding: 0 4px; margin: 0 2px; background: transparent; border: none;
  color: #8fb4ff; text-decoration: underline; text-underline-offset: 3px;
  font-size: inherit; cursor: pointer; min-height: 0;
}
.linkBtn:hover { background: transparent; color: #b7ceff; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  .steps { flex-wrap: wrap; gap: 6px; }
  .steps li { flex: 1 1 0; text-align: center; padding: 7px 8px; font-size: 12px; }

  .card { padding: 14px; border-radius: 14px; }
  .head { flex-wrap: wrap; gap: 2px 10px; }
  .head h2 { margin-bottom: 6px; font-size: 17px; }

  .toolbar { flex-wrap: wrap; }
  .toolbar input { flex: 1 1 100%; }
  .toolbar button { flex: 1; }

  .courses { grid-template-columns: 1fr; gap: 8px; }
  .course { padding: 11px 12px; }
  .course .t { white-space: normal; line-height: 1.35; }
  .course .k { max-width: 46%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

  .pager { flex-wrap: wrap; gap: 6px; }
  .pager button { padding: 8px 10px; font-size: 12.5px; }
  .pager button:first-child, .pager button:last-child { flex: 0 0 46px; }
  .pager button:nth-child(2), .pager button:nth-child(4) { flex: 1; }
  .pn { min-width: 0; flex: 0 0 auto; }

  .switches { grid-template-columns: 1fr; gap: 8px; }
  .sw { padding: 14px 12px; }

  /* 主按钮在下方更好按：竖排时主按钮放最后（DOM 顺序已是主按钮在后） */
  .bar { flex-direction: column; align-items: stretch; gap: 8px; }
  .bar button { width: 100%; }

  .dialog { width: 100%; max-width: 430px; }
}

@media (max-width: 700px) {
  .courses { grid-template-columns: 1fr; }
  .switches { grid-template-columns: 1fr; }
  .steps { flex-wrap: wrap; }
  .steps li { font-size: 12px; padding: 5px 10px; }
}
</style>
