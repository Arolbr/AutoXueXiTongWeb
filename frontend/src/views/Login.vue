<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { api, deviceId, markLogin, setMode, setToken } from "../api";
import { connectLogin } from "../ws";

const props = defineProps<{ notice?: string }>();
const emit = defineEmits<{ (e: "logged", payload: { name: string; admin: boolean }): void }>();

const admin = ref(false);
const username = ref("");
const password = ref("");
const busy = ref(false);
const error = ref("");
const captcha = ref<{ image: string; attempt: number } | null>(null);
const captchaInput = ref("");
let loginId = "";
let close: (() => void) | null = null;
let pollTimer: number | undefined;

/** WS 之外的兜底：每 2 秒查一次登录状态，覆盖"结果先到、WS 后连"或 WS 被代理断开的情况 */
function startPoll() {
  stopPoll();
  pollTimer = window.setInterval(async () => {
    if (!loginId || !busy.value) return;
    try {
      const st = await api.loginStatus(loginId, admin.value ? "admin" : "user", deviceId());
      if (st && (st.ok || st.error)) {
        stopPoll();
        await onEvent({ type: "login", ok: !!st.ok, error: st.error });
      }
    } catch {
      /* 还在跑，继续等 */
    }
  }, 2000);
}

function stopPoll() {
  if (pollTimer) { window.clearInterval(pollTimer); pollTimer = undefined; }
}

function friendly(msg: string): string {
  let s = (msg || "").trim();
  if (!s) return "登录失败，请稍后重试";
  // 后端可能叠了 "LoginError: " 和重复的「登录失败: 」，先剥干净
  s = s.replace(/^[A-Za-z]*Error[:：]\s*/, "").replace(/^登录失败[:：]\s*/, "").trim();
  if (s.includes("封禁")) return "登录失败: 该账号已被管理员封禁，请联系管理员";
  if (!s) return "登录失败，请稍后重试";
  if (s.startsWith("{") || s.includes("Forbidden")) return "登录失败: 账号或密码不正确（或权限不足）";
  // 多种登录方式失败时后端会把原因用「；」串起来。
  // 优先展示学习通的原话，把「xxx 未拿到有效会话（status=2…）」这类内部措辞过滤掉。
  const parts = s.split(/[；;]/).map((x) => x.trim()).filter(Boolean);
  const human = parts.find((p) => !/未拿到有效会话|^status=|result=|未给原因/.test(p)) || parts[0] || s;
  return "登录失败: " + human;
}

function switchMode(toAdmin: boolean) {
  admin.value = toAdmin;
  error.value = "";
}

async function submit() {
  busy.value = true;
  error.value = "";
  captcha.value = null;
  // 兜底：后端登录进程卡死时别让按钮一直转
  stopWatchdog();
  watchdog = window.setTimeout(() => {
    if (busy.value) {
      busy.value = false;
      error.value = "登录超时：学习通没有在 150 秒内返回（可能需要验证码），请重试";
    }
  }, 150000);
  try {
    const r = await api.login(username.value.trim(), password.value,
      admin.value ? "admin" : "user", deviceId());
    loginId = r.loginId;
    close = connectLogin(loginId, onEvent);
    startPoll();
  } catch (e: any) {
    error.value = friendly(e.message);
    busy.value = false;
    stopWatchdog();
  }
}

let watchdog: number | undefined;
function stopWatchdog() {
  if (watchdog) { window.clearTimeout(watchdog); watchdog = undefined; }
}

async function onEvent(evt: any) {
  if (evt.type === "captcha") {
    captcha.value = { image: evt.image, attempt: evt.attempt };
    captchaInput.value = "";
    return;
  }
  if (evt.type === "login") {
    stopPoll();
    if (!evt.ok) {
      error.value = friendly(evt.error || "");
      busy.value = false;
      stopWatchdog();
      return;
    }
    const st = await api.loginStatus(loginId, admin.value ? "admin" : "user", deviceId());
    if (!st?.ok || !st.token) {
      error.value = friendly(st?.error || "登录状态异常");
      busy.value = false;
      stopWatchdog();
      return;
    }

    setMode(admin.value);
    setToken(st.token, admin.value);
    markLogin();

    if (admin.value) {
      // 管理员入口：验证这个号是否真的有 admin 权限
      try {
        await api.adminUsers();
      } catch (e: any) {
        setToken("", true);
        setMode(false);
        error.value = "登录失败: 该账号不是管理员，请用管理员账号登录";
        busy.value = false;
        stopWatchdog();
        return;
      }
    }
    localStorage.setItem(admin.value ? "admin_who" : "who", st.name || username.value);
    stopWatchdog();
    emit("logged", { name: st.name || username.value, admin: admin.value });
  }
}

async function submitCaptcha() {
  if (!captcha.value) return;
  await api.loginCaptcha(loginId, captchaInput.value.trim());
  captcha.value = null;
}

onBeforeUnmount(() => close?.());

onMounted(() => {
  // 被封禁 / 会话过期被踢回来时，把原因写在登录框上，别让人以为是自己密码错了
  const hint = localStorage.getItem("auth_hint") || localStorage.getItem("banned_hint");
  if (hint) {
    error.value = hint;
    localStorage.removeItem("auth_hint");
    localStorage.removeItem("banned_hint");
  }
});
</script>

<template>
  <div class="wrap">
    <div class="card">
      <div class="head">
        <div class="logo" :class="{ admin }">{{ admin ? "SuperStar 管理后台" : "SuperStar" }}</div>
        <div class="sub">{{ admin ? "仅管理员可用" : "学习通自动化控制台" }}</div>
        <div class="tagline">开源 · 透明 · 持续维护</div>
      </div>

      <div class="tabs">
        <button :class="{ primary: !admin }" @click="switchMode(false)">用户登录</button>
        <button :class="{ primary: admin }" @click="switchMode(true)">管理员登录</button>
      </div>

      <label class="field">
        <span>学习通账号</span>
        <input v-model="username" placeholder="手机号 / 学号" autocomplete="username" />
      </label>
      <label class="field">
        <span>密码</span>
        <input v-model="password" type="password" placeholder="学习通密码"
               autocomplete="current-password" @keyup.enter="submit" />
      </label>

      <p v-if="props.notice && !error" class="warn">{{ props.notice }}</p>
      <p v-if="error" class="err">{{ error }}</p>

      <button class="primary block" :disabled="busy || !username || !password" @click="submit">
        {{ busy ? "登录中…" : admin ? "以管理员身份登录" : "登录" }}
      </button>

      <p class="foot">
        {{ admin ? "管理员入口只提供管理功能，不会进入刷课界面。" : "普通用户不显示管理功能。" }}
      </p>
    </div>

    <div v-if="captcha" class="mask">
      <div class="cap">
        <h3>请输入验证码（第 {{ captcha.attempt }} 次）</h3>
        <img :src="`data:image/png;base64,${captcha.image}`" alt="captcha" />
        <div class="row">
          <input v-model="captchaInput" placeholder="验证码" @keyup.enter="submitCaptcha" />
          <button class="primary" @click="submitCaptcha">提交</button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.wrap { min-height: 100vh; min-height: 100dvh; display: grid; place-items: center; padding: 24px; }
.card {
  width: min(390px, 100%); background: rgba(21,27,38,.88); border: 1px solid var(--line);
  border-radius: 18px; padding: 28px; backdrop-filter: blur(10px);
  box-shadow: 0 24px 60px rgba(0,0,0,.45);
}
.head { text-align: center; margin-bottom: 18px; }
.logo {
  font-size: 25px; font-weight: 700; letter-spacing: 1px;
  background: linear-gradient(120deg, #7aa2ff, #b98cff);
  -webkit-background-clip: text; color: transparent;
}
.logo.admin { background: linear-gradient(120deg, #ffb86b, #ff7a90); -webkit-background-clip: text; }
.sub { color: var(--muted); font-size: 12px; margin-top: 6px; }
.tagline { color: var(--muted); font-size: 11px; letter-spacing: 1px; opacity: .78; margin-top: 8px; }
.tabs { display: flex; gap: 8px; margin-bottom: 18px; }
.tabs button { flex: 1; font-size: 13px; }
.field { display: grid; gap: 6px; margin-bottom: 14px; font-size: 13px; color: var(--muted); }
.field input { width: 100%; }
.block { width: 100%; margin-top: 6px; padding: 11px; }
.foot { color: var(--muted); font-size: 12px; text-align: center; margin: 16px 0 0; }
.mask { position: fixed; inset: 0; background: rgba(4,6,10,.72); display: grid; place-items: center; padding: 16px; }
.cap { background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 20px; width: min(330px, 100%); }
.cap img { display: block; width: 100%; margin: 10px 0; border-radius: 8px; background: #fff; }
.row { display: flex; gap: 8px; }
.row input { flex: 1; min-width: 0; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  .wrap { padding: 20px 16px; align-items: start; padding-top: 8vh; }
  .card { padding: 22px 18px; border-radius: 16px; }
  .logo { font-size: 22px; }
  .cap { padding: 18px 16px; }
}

@media (max-width: 400px) {
  .wrap { padding-top: 5vh; }
  .tabs button { font-size: 12.5px; padding: 10px 6px; }
}
</style>
