<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { isAdminMode, api, setMode, setToken, token } from "./api";
import { connectUser } from "./ws";
import TaskDetail from "./views/TaskDetail.vue";
import TaskList from "./views/TaskList.vue";
import Admin from "./views/Admin.vue";
import Login from "./views/Login.vue";
import Wizard from "./views/Wizard.vue";
import QuoteBar from "./components/QuoteBar.vue";
import SiteFooter from "./components/SiteFooter.vue";
import Advanced from "./views/Advanced.vue";
import QuotaUser from "./views/QuotaUser.vue";

type Tab = "wizard" | "tasks" | "advanced" | "redeem";

const BUILD_TAG = "1206-164604";
console.info("[build]", BUILD_TAG, "登录态不会再被任何请求失败清掉");

const adminMode = ref(isAdminMode() && !!localStorage.getItem("admin_token"));
const logged = ref(adminMode.value ? !!localStorage.getItem("admin_token") : !!token());
const who = ref(adminMode.value
  ? localStorage.getItem("admin_who") || ""
  : localStorage.getItem("who") || "");
const tab = ref<Tab>("wizard");
const detailId = ref<number | null>(null);

// 手机端：字幕不放进导航栏（否则导航变厚），改为导航下方单独一条
const mq = window.matchMedia("(max-width: 720px)");
const isMobile = ref(mq.matches);
mq.addEventListener("change", (e) => { isMobile.value = e.matches; });

// ---- DIAG：定位"为什么回登录页" ----
function diag(where: string) {
  console.info("[DIAG]", where, {
    logged: logged.value,
    admin: adminMode.value,
    mode: localStorage.getItem("mode"),
    hasUserToken: !!localStorage.getItem("token"),
    hasAdminToken: !!localStorage.getItem("admin_token")
  });
}
(window as any).__diag = diag;

// TRACE-NAV：如果发生整页刷新，能看到这行
console.info("[TRACE-NAV] App module loaded", performance.now().toFixed(0));
window.addEventListener("beforeunload", () => console.warn("[TRACE-NAV] 页面即将卸载/刷新"));
window.addEventListener("error", (e) => console.error("[TRACE-ERR]", e.message, e.filename, e.lineno));
const kickedNotice = ref(sessionStorage.getItem("kicked") || "");

function onKicked() {
  // 只提示，不登出：登出只能由用户点「退出」触发
  kickedNotice.value = sessionStorage.getItem("kicked") || "会话状态变化，如数据异常请重新登录";
}

onMounted(() => window.addEventListener("ss:kicked", onKicked));
onBeforeUnmount(() => window.removeEventListener("ss:kicked", onKicked));

// ---- 背景图：直接铺在 body 上，所有页面（含登录页）都吃得到 ----
/** 只保留 yppp / none；未设置或老版本存的 neko/setu/waifu 一律迁到 yppp */
function normalizeBg(src: string | null | undefined): string {
  return src === "none" ? "none" : "yppp";
}
const bgSource = ref(normalizeBg(localStorage.getItem("bg_source")));
const bgNonce = ref(Date.now());
const bgTip = ref("换一张背景");

/** 图没加载出来时的兜底：根据 seed 变色，保证"点一下"肉眼能看见变化。 */
function fallbackGradient(seed: number): string {
  const h1 = 200 + (seed % 55);
  const h2 = 285 + (seed % 50);
  return `radial-gradient(1200px 800px at 18% 8%, hsla(${h1},58%,42%,.55), transparent 60%),` +
    `radial-gradient(900px 700px at 88% 82%, hsla(${h2},52%,36%,.5), transparent 62%),` +
    `linear-gradient(160deg, #0a0d14, #101520)`;
}

const bgToast = ref("");
let toastTimer: number | undefined;
function toast(text: string) {
  bgToast.value = text;
  if (toastTimer) window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => (bgToast.value = ""), 3000);
}

function paint(backgroundImage: string, cover = false) {
  const b = document.body.style;
  b.backgroundImage = backgroundImage;
  b.backgroundSize = cover ? "auto, cover" : "auto";
  b.backgroundPosition = "center";
  b.backgroundAttachment = "fixed";
  b.backgroundRepeat = "no-repeat";
}

function setBgFallback(seed: number) {
  paint(fallbackGradient(seed));
}

function setBgImage(url: string) {
  // 遮罩要够深，否则浅色背景图会把表格和提示文字压得看不清
  paint(`linear-gradient(rgba(8,10,16,.72), rgba(8,10,16,.86)), url("${url}")`, true);
}

/** 预加载探测：能加载出来才用，超时就当没拿到（这些 CDN 在部分网络下很慢）。 */
function probeImage(url: string, ms: number): Promise<boolean> {
  return new Promise((resolve) => {
    const img = new Image();
    const timer = window.setTimeout(() => resolve(false), ms);
    img.onload = () => { window.clearTimeout(timer); resolve(true); };
    img.onerror = () => { window.clearTimeout(timer); resolve(false); };
    img.src = url;
  });
}

async function applyBg() {
  const src = bgSource.value;
  if (src === "none") {
    document.body.style.backgroundImage = "";
    return;
  }
  setBgFallback(bgNonce.value);   // 先铺渐变：等比图的时候界面不难看，也保证"有变化"
  const ctl = new AbortController();
  const cutoff = window.setTimeout(() => ctl.abort(), 8000);
  try {
    const r = await fetch(`/api/bg?source=${encodeURIComponent(src)}&t=${bgNonce.value}`, { signal: ctl.signal });
    window.clearTimeout(cutoff);
    if (!r.ok) {
      toast(`背景接口 ${r.status}：后端可能是旧版本，重启一下后端`);
      return;
    }
    const j: any = await r.json();
    if (!j?.ok || !j.url) {
      toast(j?.error || "三个源都拿不到图，已用渐变背景");
      return;
    }
    const ok = await probeImage(j.url, 4000);
    if (ok) {
      setBgImage(j.url);
      toast(`背景已更换（${j.source}）`);
    } else {
      setBgFallback(bgNonce.value);
      toast(`图片没下载下来（${j.source}），已用渐变背景`);
    }
  } catch (e: any) {
    window.clearTimeout(cutoff);
    const aborted = String(e?.name || "").includes("Abort");
    toast(aborted ? "背景服务响应慢（图片源不可达），已用渐变背景"
                  : "背景请求失败：" + String(e?.message || e).slice(0, 40));
  }
}

function refreshBg() {
  bgNonce.value = Date.now();
  bgTip.value = "换一张…";
  toast("正在换背景…");
  applyBg().finally(() => (bgTip.value = "换一张背景"));
}

async function loadBgSetting() {
  if (!adminMode.value) {
    try {
      const r: any = await api.settings();
      const src = r?.adv?.["ui.background"];
      if (typeof src === "string" && src) {
        bgSource.value = normalizeBg(src);
        localStorage.setItem("bg_source", bgSource.value);
      }
    } catch {
      // 没登录 / 没配置就用本地缓存
    }
  }
  applyBg();
  window.addEventListener("superstar:bg", onBgChanged as EventListener);
}

watch(bgSource, applyBg);

// ---- 被封禁 / 会话过期时立刻退回登录页：WebSocket 推送 + API 401 双保险 ----
let closeUser: (() => void) | null = null;
let heartbeat: number | undefined;

function stopUserSocket() {
  closeUser?.();
  closeUser = null;
}

function startUserSocket() {
  stopUserSocket();
  if (adminMode.value) return;
  const tk = token();
  if (!tk) return;
  closeUser = connectUser(tk, (evt: any) => {
    const kind = typeof evt === "string" ? evt : (evt && evt.type) || "";
    if (kind === "banned") {
      forceLogout("该账号已被管理员封禁，请联系管理员");
    } else if (kind === "change") {
      // 服务端提示"你的数据变了"（任务/配额等），只刷新，不当封禁
      try { window.dispatchEvent(new CustomEvent("ss-change", { detail: evt })); } catch { /* ignore */ }
    }
  });
}

function forceLogout(reason: string) {
  // 只做提示，绝不自动登出（登出必须用户手动点「退出」）
  kickedNotice.value = reason || "会话状态变化，若数据异常请手动退出后重新登录";
}

function onBannedEvent(e: Event) {
  const detail = (e as CustomEvent).detail as string;
  forceLogout(detail || "该账号已被管理员封禁");
}

function onExpiredEvent(e: Event) {
  // 只提示，不登出
  const msg = (e as CustomEvent).detail || "会话状态变化";
  console.warn("[session]", msg);
}

function onLogged(p: { name: string; admin: boolean }) {
  kickedNotice.value = "";
  sessionStorage.removeItem("kicked");
  adminMode.value = p.admin;
  logged.value = true;
  who.value = p.name;
  tab.value = "wizard";
  detailId.value = null;
  startUserSocket();
}

function switchToUser() {
  // 管理员也想刷课：切回普通模式，用同一份 token（后端只认账号权限，不认模式）
  setMode(false);
  adminMode.value = false;
  logged.value = !!token();
  who.value = localStorage.getItem("who") || who.value;
  startUserSocket();
}

function logout() {
  stopUserSocket();
  if (adminMode.value) { setToken("", true); localStorage.removeItem("admin_who"); }
  else { setToken(""); localStorage.removeItem("who"); }
  setMode(false);
  logged.value = false;
  adminMode.value = false;
  who.value = "";
}

onMounted(() => {
  diag("mounted");
  if (logged.value && !adminMode.value) startUserSocket();
  window.addEventListener("superstar:banned", onBannedEvent as EventListener);
  window.addEventListener("superstar:expired", onExpiredEvent as EventListener);
  // 高级设置里改了背景源：立即换
  window.addEventListener("superstar:bg", onBgChanged as EventListener);
  applyBg();
  if (logged.value) loadBgSetting();
  // 心跳：页面闲着的时候也要能发现会话过期（否则用户挂一晚上，第二天点什么都报错）
  heartbeat = window.setInterval(async () => {
    if (!logged.value || adminMode.value) return;
    try {
      await api.quota();
    } catch { /* 401 已在 api.ts 里派发事件 */ }
  }, 60000);
});

function onBgChanged() {
  bgSource.value = normalizeBg(localStorage.getItem("bg_source"));
  refreshBg();
}

onBeforeUnmount(() => {
  window.removeEventListener("superstar:banned", onBannedEvent as EventListener);
  window.removeEventListener("superstar:expired", onExpiredEvent as EventListener);
  window.removeEventListener("superstar:bg", onBgChanged as EventListener);
  document.body.style.backgroundImage = "";
  if (heartbeat) window.clearInterval(heartbeat);
  stopUserSocket();
});
</script>

<template>
  <div class="app-shell">
    <div class="app-body">
  <!-- 换背景：所有页面都能点，登录页也有 -->
  <button class="bg-btn" :title="bgTip" @click="refreshBg">🎨</button>
  <div v-if="bgToast" class="bg-toast">{{ bgToast }}</div>

  <Login v-if="!logged" :notice="kickedNotice" @logged="onLogged" />

  <!-- 管理员：只有管理功能 -->
  <template v-else-if="adminMode">
    <header class="admin-head">
      <div class="logoBlock">
        <div class="brandRow">
          <div class="logo admin">SuperStar 管理后台</div>
          <span class="brandTag">开源 · 透明 · 持续维护</span>
        </div>
        <QuoteBar v-if="!isMobile" compact />
      </div>
      <div class="me">
        <span>{{ who }}</span>
        <button class="ghost" @click="switchToUser">切换到刷课</button>
        <button class="ghost" @click="logout">退出</button>
      </div>
    </header>
    <QuoteBar v-if="isMobile" class="mobileQuote" />
    <main class="wide"><Admin /></main>
  </template>

  <!-- 普通用户：看不到管理 -->
  <template v-else>
    <header>
      <div class="logoBlock">
        <div class="brandRow">
          <div class="logo">SuperStar</div>
          <span class="brandTag">开源 · 透明 · 持续维护</span>
        </div>
        <QuoteBar v-if="!isMobile" compact />
      </div>
      <nav>
        <button :class="{ primary: tab === 'wizard' }" @click="tab = 'wizard'; detailId = null">开始刷课</button>
        <button :class="{ primary: tab === 'tasks' }" @click="tab = 'tasks'; diag('click-tasks')">我的任务</button>
        <button :class="{ primary: tab === 'advanced' }" @click="tab = 'advanced'">高级</button>
        <button :class="{ primary: tab === 'redeem' }" @click="tab = 'redeem'; detailId = null">卡密兑换</button>
      </nav>
      <div class="me">
        <span>{{ who }}</span>
        <button class="ghost" @click="logout">退出</button>
      </div>
    </header>

    <QuoteBar v-if="isMobile" class="mobileQuote" />

    <main class="with-tabbar">
      <Wizard v-if="tab === 'wizard'"
              @started="(id: number) => { detailId = id; tab = 'tasks'; }"
              @open-advanced="tab = 'advanced'; detailId = null" />
      <template v-else-if="tab === 'tasks'">
        <TaskDetail v-if="detailId !== null" :task-id="detailId" @back="detailId = null" />
        <TaskList v-else @open="(id: number) => (detailId = id)" />
      </template>
      <Advanced v-else-if="tab === 'advanced'" />
      <QuotaUser v-else-if="tab === 'redeem'" />
      <Advanced v-else />
    </main>
  </template>
    </div>
    <SiteFooter />
  </div>
</template>

<style scoped>
.app-shell { min-height: 100vh; min-height: 100dvh; display: flex; flex-direction: column; }
.app-body { flex: 1 1 auto; display: flex; flex-direction: column; min-width: 0; }
/* 登录页原先自己撑满 100vh，会把页脚挤出首屏；放进 app-shell 后让内容区自适应高度 */
.app-body :deep(.wrap) { min-height: auto !important; flex: 1 1 auto; }

/* 换一张背景：固定在右下，手机端抬高避开底部导航 */
.bg-btn {
  position: fixed; right: 14px; bottom: 88px; z-index: 45;
  width: 46px; height: 46px; border-radius: 50%;
  display: grid; place-items: center;
  font-size: 19px; line-height: 1;
  background: rgba(28,36,50,.88);
  border: 1px solid var(--line);
  color: #cfe0ff; cursor: pointer;
  -webkit-backdrop-filter: blur(6px);
  backdrop-filter: blur(6px);
  transition: transform .15s, background .15s;
}
.bg-btn:hover { background: rgba(40,52,72,.95); }
.bg-btn:active { transform: scale(.94); }

/* 换背景的反馈条：图下不动时至少能让人知道发生了什么 */
.bg-toast {
  position: fixed; left: 50%; transform: translateX(-50%);
  bottom: 150px; z-index: 70;
  max-width: min(92vw, 420px);
  padding: 9px 14px; border-radius: 10px;
  background: rgba(20,26,36,.95); border: 1px solid var(--line);
  color: #dbe6f7; font-size: 12.5px; line-height: 1.4;
  box-shadow: 0 8px 24px rgba(0,0,0,.35);
  word-break: break-word;
}
@media (min-width: 721px) {
  .bg-toast { bottom: 84px; }
}
@media (min-width: 721px) {
  .bg-btn { bottom: 22px; right: 22px; }
}

header {
  display: flex; align-items: center; gap: 20px; padding: 12px 24px;
  border-bottom: 1px solid var(--line); position: sticky; top: 0; z-index: 10;
  background: rgba(11,14,20,.86); backdrop-filter: blur(8px);
}
header.admin-head { border-bottom-color: rgba(255,150,90,.28); }
.mobileQuote { display: block; }
@media (max-width: 720px) {
  .mobileQuote :deep(.quote) { padding: 4px 8px 0; }
  .mobileQuote :deep(.mask) { padding: 4px 8px; border-radius: 6px; }
  .mobileQuote :deep(.text) { font-size: 11px; letter-spacing: .6px; }
  .mobileQuote :deep(.copy) { padding-right: 70px; }
}
.logoBlock { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.brandRow { display: flex; align-items: baseline; gap: 10px; min-width: 0; }
.brandTag {
  color: var(--muted);
  font-size: 11px;
  letter-spacing: .7px;
  white-space: nowrap;
  opacity: .88;
}
.logo {
  font-weight: 700; letter-spacing: 1px;
  background: linear-gradient(120deg, #7aa2ff, #b98cff);
  -webkit-background-clip: text; color: transparent;
}
.logo.admin { background: linear-gradient(120deg, #ffb86b, #ff7a90); -webkit-background-clip: text; }
nav { display: flex; gap: 8px; }
.me { margin-left: auto; display: flex; align-items: center; gap: 10px; color: var(--muted); font-size: 13px; }
.ghost { background: transparent; }
main { padding: 24px; max-width: 1200px; margin: 0 auto; }
main.wide { max-width: 1400px; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  /* 注意：backdrop-filter 会让 header 成为 fixed 子元素的包含块，
     底部导航就会"固定"在 header 里而不是屏幕上——手机端改成不透明底 + 关掉模糊。 */
  header {
    padding: 10px 14px; gap: 10px;
    background: #0b0e14;
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
  .logo { font-size: 14px; letter-spacing: .3px; }
  .brandTag { display: none; }
  header { padding: 8px 12px; }
  .me { font-size: 12px; gap: 8px; }
  .me span { max-width: 34vw; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  header.admin-head { flex-wrap: wrap; }
  header.admin-head .me { margin-left: auto; }
  header.admin-head .me button { padding: 8px 10px; font-size: 12px; min-height: 38px; }

  /* 导航搬到底部：拇指够得着，也不挤占顶部空间 */
  header nav {
    position: fixed; left: 0; right: 0; bottom: 0; z-index: 30;
    display: grid; grid-template-columns: repeat(3, 1fr); gap: 6px;
    padding: 8px 10px calc(8px + env(safe-area-inset-bottom));
    background: rgba(11,14,20,.96);
    backdrop-filter: blur(12px);
    border-top: 1px solid var(--line);
    box-shadow: 0 -8px 24px rgba(0,0,0,.35);
  }
  header nav button {
    min-height: 46px;
    font-size: 13px;
    padding: 8px 6px;
    border-radius: 12px;
  }

  main { padding: 16px 12px 24px; }
  main.with-tabbar { padding-bottom: calc(84px + env(safe-area-inset-bottom)); }
}

@media (max-width: 420px) {
  header nav button { font-size: 12.5px; padding: 8px 4px; }
  /* 窄屏也要保留用户名：只压缩宽度 + 省略号，不隐藏 */
  .me span { max-width: 24vw; font-size: 12px; }
}

@media (max-width: 900px) {
  /* 顶栏第一行：logo 在左、用户/退出在右，同一行不换行 */
  header { flex-wrap: nowrap; align-items: center; }
  .logoBlock { flex: 1 1 auto; min-width: 0; }
  .me { width: auto; flex: 0 0 auto; justify-content: flex-end; }
  .logo { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
}
</style>
