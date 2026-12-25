<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { api, deviceId, markLogin, setMode, setToken } from "../api";
import { connectLogin } from "../ws";

const props = defineProps<{ notice?: string }>();
const emit = defineEmits<{ (e: "logged", payload: { name: string; admin: boolean }): void }>();

type LoginMethod = "password" | "sms" | "qr";

const admin = ref(false);
const method = ref<LoginMethod>("password");
const username = ref("");
const password = ref("");
const busy = ref(false);
const error = ref("");
const captcha = ref<{ image: string; attempt: number } | null>(null);
const captchaInput = ref("");
let loginId = "";
let close: (() => void) | null = null;
let pollTimer: number | undefined;
let polling = false;
let watchdog: number | undefined;

// ---- 手机验证码登录状态 ----
const smsPhone = ref("");
const smsCode = ref("");
const smsHint = ref("");
const smsError = ref("");
const smsSending = ref(false);
const smsCooldown = ref(0);
let smsLoginId = "";
let smsPhoneBound = "";
let smsReady = false;
let cooldownTimer: number | undefined;
let smsCaptchaInstance: any = null;
let captchaScriptPromise: Promise<void> | null = null;

// ---- 扫码登录状态 ----
const qrImage = ref("");
const qrStatus = ref("");
const qrError = ref("");
const qrLoading = ref(false);
let qrLoginId = "";
let qrToken = 0;

/** WS 之外的兜底：每 2 秒查一次登录状态，覆盖"结果先到、WS 后连"或 WS 被代理断开的情况 */
function startPoll() {
  stopPoll();
  polling = true;
  pollTimer = window.setInterval(async () => {
    if (!loginId || !polling) return;
    try {
      const st = await api.loginStatus(loginId, admin.value ? "admin" : "user", deviceId());
      if (st && (st.ok || st.error)) {
        stopPoll();
        // 轮询拿到的 st 已经是完整结果（ok=true 时带 token/name），直接复用，别再请求第二次
        await onEvent({ type: "login", ok: !!st.ok, error: st.error, preverified: st });
      }
    } catch {
      /* 还在跑，继续等 */
    }
  }, 2000);
}

function stopPoll() {
  polling = false;
  if (pollTimer) { window.clearInterval(pollTimer); pollTimer = undefined; }
}

function stopWatchdog() {
  if (watchdog) { window.clearTimeout(watchdog); watchdog = undefined; }
}

function clearCooldown() {
  if (cooldownTimer) { window.clearInterval(cooldownTimer); cooldownTimer = undefined; }
  smsCooldown.value = 0;
}

function startCooldown(sec = 60) {
  clearCooldown();
  smsCooldown.value = sec;
  cooldownTimer = window.setInterval(() => {
    if (smsCooldown.value > 1) smsCooldown.value -= 1;
    else clearCooldown();
  }, 1000);
}

function closeStream() {
  try { close?.(); } catch { /* ignore */ }
  close = null;
  stopPoll();
  stopWatchdog();
}

/** 取消当前所有等待中的登录会话（切换登录方式 / 切换用户与管理员 / 离开页面） */
function cancelActive() {
  qrToken += 1;
  closeStream();
  const ids = new Set<string>();
  if (loginId) ids.add(loginId);
  if (smsLoginId) ids.add(smsLoginId);
  if (qrLoginId) ids.add(qrLoginId);
  loginId = "";
  smsLoginId = "";
  smsPhoneBound = "";
  smsReady = false;
  qrLoginId = "";
  busy.value = false;
  smsSending.value = false;
  qrLoading.value = false;
  for (const id of ids) api.cancelLogin(id).catch(() => {});
}

function friendly(msg: string): string {
  let s = (msg || "").trim();
  if (!s) return "登录失败，请稍后重试";
  s = s.replace(/^[A-Za-z]*Error[:：]\s*/, "").replace(/^登录失败[:：]\s*/, "").trim();
  if (s.includes("封禁")) return "登录失败: 该账号已被管理员封禁，请联系管理员";
  if (!s) return "登录失败，请稍后重试";
  if (s.startsWith("{") || s.includes("Forbidden")) return "登录失败: 账号或密码不正确（或权限不足）";
  const parts = s.split(/[；;]/).map((x) => x.trim()).filter(Boolean);
  const human = parts.find((p) => !/未拿到有效会话|^status=|result=|未给原因/.test(p)) || parts[0] || s;
  return "登录失败: " + human;
}

function switchMode(toAdmin: boolean) {
  if (admin.value === toAdmin) return;
  admin.value = toAdmin;
  error.value = "";
}

function selectMethod(m: LoginMethod) {
  if (admin.value && m !== "password") return;
  if (method.value === m) return;
  method.value = m;
}

watch(admin, (val) => {
  cancelActive();
  if (val) method.value = "password";
  error.value = "";
  smsError.value = "";
  smsHint.value = "";
  qrError.value = "";
  qrStatus.value = "";
  qrImage.value = "";
  clearCooldown();
});

watch(method, (m, old) => {
  if (old === m) return;
  cancelActive();
  error.value = "";
  smsError.value = "";
  smsHint.value = "";
  smsCode.value = "";
  qrError.value = "";
  qrStatus.value = "";
  qrImage.value = "";
  if (m === "sms") clearCooldown();
  if (m === "qr" && !admin.value) startQr();
});

async function submit() {
  busy.value = true;
  error.value = "";
  captcha.value = null;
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
    close = connectLogin(loginId, r.wsTicket, onEvent);
    startPoll();
  } catch (e: any) {
    error.value = friendly(e.message);
    busy.value = false;
    stopWatchdog();
  }
}

// ------------------------------------------------------------ 扫码登录 ----
async function startQr() {
  qrToken += 1;
  const myToken = qrToken;
  closeStream();
  qrImage.value = "";
  qrStatus.value = "";
  qrError.value = "";
  qrLoading.value = true;
  try {
    const r = await api.qrStart(deviceId());
    if (myToken !== qrToken || method.value !== "qr" || admin.value) {
      api.cancelLogin(r.loginId).catch(() => {});
      return;
    }
    qrLoginId = r.loginId;
    loginId = qrLoginId;
    close = connectLogin(qrLoginId, r.wsTicket, onEvent);
    startPoll();
  } catch (e: any) {
    if (myToken === qrToken) {
      qrLoading.value = false;
      qrError.value = e?.message || "获取学习通登录二维码失败，请重试";
    }
  }
}

async function refreshQr() {
  if (qrLoading.value) return;
  const old = qrLoginId;
  closeStream();
  loginId = "";
  qrLoginId = "";
  if (old) { try { await api.cancelLogin(old); } catch { /* ignore */ } }
  await startQr();
}

// ------------------------------------------------------------ 手机验证码登录 ----
function loadScriptOnce(src: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const s = document.createElement("script");
    s.src = src;
    s.async = true;
    s.onload = () => resolve();
    s.onerror = () => reject(new Error("学习通安全验证脚本加载失败，请检查网络后重试"));
    document.head.appendChild(s);
  });
}

/** 学习通官方点选验证组件依赖 jQuery；仅在需要时按需加载，不影响密码登录 */
async function ensureCaptchaScripts(): Promise<void> {
  if (!captchaScriptPromise) {
    captchaScriptPromise = (async () => {
      const w = window as any;
      if (!w.jQuery) {
        await loadScriptOnce("https://passport2-static.chaoxing.com/js/jquery.min.js");
      }
      if (!w.initCXCaptcha) {
        await loadScriptOnce(`https://captcha.chaoxing.com/load.min.js?t=${Math.floor(Date.now() / 600000)}`);
      }
      if (typeof (window as any).initCXCaptcha !== "function") {
        throw new Error("学习通安全验证加载失败，请稍后重试");
      }
    })().catch((e) => {
      captchaScriptPromise = null;
      throw e;
    });
  }
  await captchaScriptPromise;
}

async function ensureSmsSession(): Promise<string> {
  const phone = smsPhone.value.trim();
  if (!/^1\d{10}$/.test(phone)) throw new Error("请输入正确的 11 位手机号");
  if (smsLoginId && smsPhoneBound === phone) return smsLoginId;
  if (smsLoginId) {
    const old = smsLoginId;
    closeStream();
    loginId = "";
    smsLoginId = "";
    smsPhoneBound = "";
    smsReady = false;
    api.cancelLogin(old).catch(() => {});
  }
  smsHint.value = "";
  smsError.value = "";
  smsCode.value = "";
  const r = await api.smsStart(phone, deviceId());
  smsLoginId = r.loginId;
  smsPhoneBound = phone;
  smsReady = false;
  loginId = smsLoginId;
  close = connectLogin(smsLoginId, r.wsTicket, onEvent);
  startPoll();
  return smsLoginId;
}

async function openSmsCaptcha() {
  if (smsSending.value || smsCooldown.value > 0) return;
  if (!/^1\d{10}$/.test(smsPhone.value.trim())) {
    smsError.value = "请输入正确的 11 位手机号";
    return;
  }
  smsSending.value = true;
  smsHint.value = "";
  smsError.value = "";
  try {
    await ensureSmsSession();
    await ensureCaptchaScripts();
    if (!smsCaptchaInstance) {
      await new Promise<void>((resolve, reject) => {
        const w = window as any;
        w.initCXCaptcha({
          captchaId: "GcXX5vewqE7DezKGlyvleKCnkTglvGpL",
          element: "#cx-captcha",
          mode: "popup",
          language: "CN",
          type: "textclick",
          onVerify: async (_err: any, data: any) => {
            const lid = smsLoginId;
            const validate = String(data?.validate || "");
            if (!lid || !validate) {
              smsSending.value = false;
              smsError.value = "安全验证结果无效，请重试";
              return;
            }
            try {
              const r = await api.smsSend(lid, validate);
              if (!r.ok) {
                smsSending.value = false;
                smsError.value = "登录会话已失效，请重新点击「获取验证码」";
              }
            } catch (e: any) {
              smsSending.value = false;
              smsError.value = friendly(e?.message || "发送验证码失败");
            }
            try { smsCaptchaInstance?.refresh?.(); } catch { /* ignore */ }
          },
        }, (instance: any) => {
          smsCaptchaInstance = instance;
          resolve();
        }, (err: any) => {
          reject(new Error("学习通安全验证初始化失败" + (err?.status ? `（HTTP ${err.status}）` : "")));
        });
      });
    }
    smsCaptchaInstance.popUp();
  } catch (e: any) {
    smsSending.value = false;
    smsError.value = e?.message || "加载学习通安全验证失败，请稍后重试";
  }
}

async function submitSms() {
  if (!smsLoginId) {
    smsError.value = "请先点击「获取验证码」";
    return;
  }
  const code = smsCode.value.replace(/\s+/g, "");
  if (!/^\d{4,6}$/.test(code)) {
    smsError.value = "请输入学习通发来的短信验证码";
    return;
  }
  busy.value = true;
  smsError.value = "";
  stopWatchdog();
  watchdog = window.setTimeout(() => {
    if (busy.value) {
      busy.value = false;
      smsError.value = "登录超时，请重试或更换登录方式";
    }
  }, 120000);
  try {
    const r = await api.smsVerify(smsLoginId, code);
    if (!r.ok) {
      busy.value = false;
      stopWatchdog();
      smsError.value = "登录会话已失效，请重新获取验证码";
    }
  } catch (e: any) {
    busy.value = false;
    stopWatchdog();
    smsError.value = friendly(e?.message || "验证码登录失败");
  }
}

async function onEvent(evt: any) {
  if (evt.type === "captcha") {
    captcha.value = { image: evt.image, attempt: evt.attempt };
    captchaInput.value = "";
    return;
  }
  if (evt.type === "sms_ready") {
    if (!evt.ok) {
      smsSending.value = false;
      smsError.value = evt.error || "验证码登录会话初始化失败";
    } else {
      smsReady = true;
    }
    return;
  }
  if (evt.type === "sms") {
    smsSending.value = false;
    if (evt.ok) {
      smsError.value = "";
      smsHint.value = evt.message || "验证码已发送，请注意查收";
      startCooldown(60);
    } else {
      smsError.value = evt.message || "发送验证码失败，请稍后重试";
    }
    return;
  }
  if (evt.type === "sms_verify") {
    busy.value = false;
    stopWatchdog();
    if (!evt.ok) smsError.value = evt.message || "验证码错误或已过期";
    return;
  }
  if (evt.type === "qr") {
    qrLoading.value = false;
    qrError.value = "";
    if (evt.image) qrImage.value = `data:${evt.mime || "image/png"};base64,${evt.image}`;
    qrStatus.value = evt.tip || "请使用学习通 APP 扫码登录";
    return;
  }
  if (evt.type === "qr_status") {
    if (evt.status === "scanned") {
      qrStatus.value = evt.nickname
        ? `已扫码：${evt.nickname}，请在手机学习通上点击确认`
        : (evt.message || "已扫码，请在手机学习通上点击确认");
    } else if (evt.status === "error") {
      qrError.value = evt.message || "扫码登录失败";
    }
    return;
  }
  if (evt.type === "login") {
    stopPoll();
    if (!evt.ok) {
      const msg = friendly(evt.error || "");
      if (method.value === "sms") {
        smsError.value = msg;
        smsSending.value = false;
      } else if (method.value === "qr") {
        qrError.value = msg;
        qrLoading.value = false;
      } else {
        error.value = msg;
      }
      busy.value = false;
      stopWatchdog();
      return;
    }
    const mode = admin.value ? "admin" : "user";
    // WS 通知走这里时需要再查一次状态；轮询兜底已经带回完整结果时直接使用，避免多打一次 /status
    let st = evt.preverified;
    if (!st) st = await api.loginStatus(loginId, mode, deviceId());
    if (!st?.ok || !st.token) {
      const msg = friendly(st?.error || "登录状态异常");
      if (method.value === "sms") smsError.value = msg;
      else if (method.value === "qr") qrError.value = msg;
      else error.value = msg;
      busy.value = false;
      stopWatchdog();
      return;
    }

    setMode(admin.value);
    setToken(st.token, admin.value);
    markLogin();

    if (admin.value) {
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
    const fallback = method.value === "sms" ? smsPhone.value.trim() : (username.value.trim() || "学习通用户");
    const whoName = st.name || fallback;
    localStorage.setItem(admin.value ? "admin_who" : "who", whoName);
    stopWatchdog();
    closeStream();
    const finishedId = loginId;
    loginId = "";
    smsLoginId = "";
    qrLoginId = "";
    if (finishedId) api.cancelLogin(finishedId).catch(() => {});
    emit("logged", { name: whoName, admin: admin.value });
  }
}

async function submitCaptcha() {
  if (!captcha.value) return;
  await api.loginCaptcha(loginId, captchaInput.value.trim());
  captcha.value = null;
}

/** 用户点学习通验证弹层的 × 关闭时，恢复「获取验证码」按钮，避免一直卡在“验证中…” */
function onDocumentClick(e: MouseEvent) {
  const el = e.target as HTMLElement | null;
  if (el && el.closest && el.closest(".cx_modal_close, .cx_icon-close")) {
    window.setTimeout(() => { if (smsSending.value) smsSending.value = false; }, 80);
  }
}

onBeforeUnmount(() => {
  document.removeEventListener("click", onDocumentClick, true);
  cancelActive();
  clearCooldown();
});

onMounted(() => {
  document.addEventListener("click", onDocumentClick, true);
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

      <div v-if="!admin" class="method-tabs" role="tablist" aria-label="用户登录方式">
        <button type="button" role="tab" :aria-selected="method === 'password'" :class="{ active: method === 'password' }" @click="selectMethod('password')">账号密码</button>
        <button type="button" role="tab" :aria-selected="method === 'sms'" :class="{ active: method === 'sms' }" @click="selectMethod('sms')">验证码登录</button>
        <button type="button" role="tab" :aria-selected="method === 'qr'" :class="{ active: method === 'qr' }" @click="selectMethod('qr')">扫码登录</button>
      </div>

      <!-- 账号密码（管理员入口只保留这一种） -->
      <template v-if="admin || method === 'password'">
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
      </template>

      <!-- 手机验证码登录（仅普通用户） -->
      <template v-else-if="method === 'sms'">
        <label class="field">
          <span>手机号</span>
          <input v-model="smsPhone" type="tel" maxlength="11" inputmode="numeric"
                 placeholder="学习通绑定的手机号" autocomplete="tel" />
        </label>
        <label class="field">
          <span>短信验证码</span>
          <div class="code-row">
            <input v-model="smsCode" maxlength="6" inputmode="numeric" placeholder="验证码"
                   autocomplete="one-time-code" @keyup.enter="submitSms" />
            <button type="button" class="code-btn" :disabled="smsSending || smsCooldown > 0" @click="openSmsCaptcha">
              {{ smsCooldown > 0 ? `${smsCooldown}s 后重发` : (smsSending ? "验证中…" : "获取验证码") }}
            </button>
          </div>
        </label>

        <p v-if="smsHint" class="ok-hint">{{ smsHint }}</p>
        <p v-if="smsError" class="err">{{ smsError }}</p>

        <button class="primary block" :disabled="busy || !smsLoginId || !smsCode" @click="submitSms">
          {{ busy ? "登录中…" : "验证码登录" }}
        </button>
        <p class="foot">验证码由学习通官方接口发送，获取前需完成学习通安全验证；也可在「学习通 APP」查看登录验证码。</p>
        <div id="cx-captcha" class="cx-captcha-host"></div>
      </template>

      <!-- 扫码登录（仅普通用户） -->
      <template v-else>
        <div class="qr-box">
          <div class="qr-frame">
            <img v-if="qrImage" :src="qrImage" alt="学习通扫码登录二维码" />
            <div v-else class="qr-placeholder">{{ qrLoading ? "正在获取二维码…" : "二维码未加载" }}</div>
          </div>
          <p class="qr-tip" :class="{ scanned: qrStatus.includes('已扫码') }">
            {{ qrStatus || "请使用学习通 APP 扫码登录" }}
          </p>
          <p v-if="qrError" class="err">{{ qrError }}</p>
          <button type="button" class="refresh-qr" :disabled="qrLoading" @click="refreshQr">刷新二维码</button>
        </div>
        <p class="foot">打开学习通 APP → 首页「扫一扫」，扫描上方二维码并在手机上确认登录。</p>
      </template>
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
.tabs { display: flex; gap: 8px; margin-bottom: 12px; }
.tabs button { flex: 1; font-size: 13px; }
.method-tabs {
  display: flex; gap: 4px; margin-bottom: 16px; padding: 3px;
  background: rgba(255,255,255,.035); border: 1px solid var(--line); border-radius: 10px;
}
.method-tabs button {
  flex: 1; padding: 7px 4px; font-size: 12px; color: var(--muted);
  background: transparent; border: none; border-radius: 8px;
}
.method-tabs button:hover { background: rgba(255,255,255,.05); color: var(--text); }
.method-tabs button.active { background: rgba(79,124,247,.2); color: #dfe9ff; font-weight: 500; }
.field { display: grid; gap: 6px; margin-bottom: 14px; font-size: 13px; color: var(--muted); }
.field input { width: 100%; }
.block { width: 100%; margin-top: 6px; padding: 11px; }
.foot { color: var(--muted); font-size: 12px; text-align: center; margin: 16px 0 0; line-height: 1.65; }
.err { color: #ff9a9a; font-size: 12px; text-align: center; margin: 4px 0 8px; }
.ok-hint { color: #7ee2a8; font-size: 12px; text-align: center; margin: 4px 0 8px; }
.code-row { display: flex; gap: 8px; }
.code-row input { flex: 1; min-width: 0; }
.code-btn { white-space: nowrap; font-size: 12px; padding: 0 12px; }
.qr-box { display: flex; flex-direction: column; align-items: center; gap: 10px; margin: 4px 0 8px; }
.qr-frame {
  width: 190px; height: 190px; padding: 8px; border-radius: 14px; background: #fff;
  display: grid; place-items: center; box-shadow: 0 10px 30px rgba(0,0,0,.3);
}
.qr-frame img { width: 100%; height: 100%; object-fit: contain; display: block; border-radius: 8px; }
.qr-placeholder { color: #6b7689; font-size: 12px; text-align: center; padding: 0 12px; line-height: 1.6; }
.qr-tip { font-size: 12px; color: var(--muted); text-align: center; margin: 0; line-height: 1.6; }
.qr-tip.scanned { color: #7ee2a8; }
.refresh-qr { font-size: 12px; padding: 6px 14px; }
.cx-captcha-host { position: relative; z-index: 0; }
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
  .method-tabs button { font-size: 11.5px; }
}
</style>
