export interface Task {
  id: number; account: string; status: string; proxy?: string;
  errorCode?: string; errorMsg?: string; createdAt?: string; finishedAt?: string;
}

/** 设备指纹：同一浏览器所有标签页共用，换设备才变。 */
export function deviceId(): string {
  let d = localStorage.getItem("deviceId");
  if (!d) {
    d = (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + Math.random())
      .replace(/-/g, "").slice(0, 32);
    localStorage.setItem("deviceId", d);
  }
  return d;
}

export function isAdminMode(): boolean { return localStorage.getItem("mode") === "admin"; }

export function token(): string {
  const primary = localStorage.getItem(isAdminMode() ? "admin_token" : "token") || "";
  if (primary) return primary;
  // 兼容旧版登录（只写过 token）：管理员模式下没有 admin_token 就退回普通 token
  return localStorage.getItem("admin_token") || localStorage.getItem("token") || "";
}

let loginAt = 0;                 // 刚登录的宽限期，避免自己踢自己
let kicked = false;

export function markLogin() { loginAt = Date.now(); kicked = false; }

// TRACE-CLEAR：谁清了 token 就打栈，定位"莫名回登录页"
(function traceClear() {
  try {
    const raw = localStorage.removeItem.bind(localStorage);
    (localStorage as any).removeItem = (k: string) => {
      if (k === "token" || k === "admin_token") {
        console.warn("[TRACE-CLEAR] 正在删除", k, new Error().stack);
      }
      return raw(k);
    };
  } catch { /* ignore */ }
})();

export function setToken(t: string, admin = false) {
  const key = admin ? "admin_token" : "token";
  if (t) localStorage.setItem(key, t);
  else localStorage.removeItem(key);
}

export function setMode(admin: boolean) {
  localStorage.setItem("mode", admin ? "admin" : "user");
}

export const SESSION_KICKED = "该账号已在其他设备登录，你已被强制退出";

/** 被顶号：清本地登录态 + 通知界面回登录页 */
function kickOut(): void {
  localStorage.removeItem("token");
  localStorage.removeItem("admin_token");
  sessionStorage.setItem("kicked", SESSION_KICKED);
  window.dispatchEvent(new Event("ss:kicked"));
}

async function req<T>(url: string, init?: RequestInit): Promise<T> {
  const headers: Record<string, string> = {};
  if (!(init?.body instanceof FormData)) headers["Content-Type"] = "application/json";
  const tk = token();
  if (tk) headers["X-Token"] = tk;
  const r = await fetch(url, { headers, ...init });
  if (!r.ok) {
    const text = await r.text();
    let msg = "";
    try {
      const j = JSON.parse(text);
      msg = j.message || j.error || "";
    } catch {
      msg = text;
    }
    // 403 统一成一句人话，别把 JSON 甩到界面上
    if (r.status === 403) {
      // 「板块已被禁用」是业务拦截，不是账号被封，别混为一谈
      const accountBanned = msg.includes("封禁") && !msg.includes("板块");
      if (!msg) msg = accountBanned ? "该账号已被管理员封禁" : "没有权限执行这个操作";
      if (accountBanned) {
        // WebSocket 断线时的兜底：让 App 立刻退回登录页
        try {
          window.dispatchEvent(new CustomEvent("superstar:banned", { detail: msg }));
        } catch { /* ignore */ }
      }
    }
    if (r.status === 401) {
      msg = msg || "登录已失效";
      console.warn("[session] 401:", url);
    }
    throw new Error(msg || `请求失败（HTTP ${r.status}）`);
  }
  return r.json() as Promise<T>;
}

async function uploadFile(url: string, file: File): Promise<any> {
  const fd = new FormData();
  fd.append("file", file);
  const r = await fetch(url, {
    method: "POST",
    headers: { "X-Token": token(), "X-Device": deviceId() },
    body: fd
  });
  const text = await r.text();
  let j: any = {};
  try { j = JSON.parse(text); } catch { j = { error: text }; }
  if (!r.ok) throw new Error(j.message || j.error || `上传失败(${r.status})`);
  return j;
}

export const api = {
  faceStatus: () => req<{ configured: boolean; path: string }>("/api/face/status"),
  faceUpload: (file: File) => uploadFile("/api/face/upload", file),
  faceClear: () => req<any>("/api/face", { method: "DELETE" }),
  tasks: () => req<Task[]>("/api/tasks"),
  create: (payload: any) => req<Task>("/api/tasks", { method: "POST", body: JSON.stringify(payload) }),
  quota: () => req<{ quota: number; active: number }>("/api/tasks/quota"),
  events: (id: number) => req<any[]>(`/api/tasks/${id}/events`),
  stop: (id: number) => req<any>(`/api/tasks/${id}/stop`, { method: "POST" }),
  deleteTask: (id: number) => req<any>(`/api/tasks/${id}`, { method: "DELETE" }),
  deleteIdleTasks: () => req<any>("/api/tasks", { method: "DELETE" }),
  adminEvents: (id: number) => req<any[]>(`/api/admin/tasks/${id}/events`),
  adminStop: (id: number) => req<any>(`/api/admin/tasks/${id}/stop`, { method: "POST" }),
  adminDeleteTask: (id: number) => req<any>(`/api/admin/tasks/${id}`, { method: "DELETE" }),
  adminDeleteIdle: () => req<any>("/api/admin/tasks", { method: "DELETE" }),
  resume: (id: number) => req<any>(`/api/tasks/${id}/resume`, { method: "POST" }),
  captcha: (id: number, value: string) =>
    req<any>(`/api/tasks/${id}/captcha`, { method: "POST", body: JSON.stringify({ value }) }),

  courses: () => req<{ key: string; title: string }[]>("/api/courses"),

  config: () => req<{ account: string; config: any; aiConfigured: boolean; banFlags?: string }>("/api/config"),
  saveConfig: (config: any) => req<any>("/api/config", { method: "PUT", body: JSON.stringify(config) }),
  aiCheck: (apiKey: string, model: string) =>
    req<{ ok: boolean; error?: string }>("/api/ai/check", { method: "POST", body: JSON.stringify({ apiKey, model }) }),
  aiSaveModel: (model: string) =>
    req<{ ok: boolean; error?: string }>("/api/ai/model", { method: "POST", body: JSON.stringify({ model }) }),
  aiVisionSave: (baseUrl: string, model: string, apiKey: string) =>
    req<{ ok: boolean; error?: string }>("/api/ai/vision", { method: "POST", body: JSON.stringify({ baseUrl, model, apiKey }) }),
  aiVisionClear: () =>
    req<{ ok: boolean }>("/api/ai/vision", { method: "DELETE" }),
  contactQr: () =>
    req<{ enabled: boolean; image?: string; mime?: string; size?: number; updatedAt?: string }>("/api/contact/qr"),
  adminContactQr: () =>
    req<{ enabled: boolean; image?: string; mime?: string; size?: number; updatedAt?: string }>("/api/admin/contact-qr"),
  adminContactQrUpload: (file: File) => {
    const fd = new FormData();
    fd.append("file", file);
    return req<any>("/api/admin/contact-qr", { method: "POST", body: fd });
  },
  adminContactQrDelete: () => req<any>("/api/admin/contact-qr", { method: "DELETE" }),

  login: (username: string, password: string, mode: "user" | "admin" = "user", device = "") =>
    req<{ loginId: string }>("/api/auth/login", { method: "POST", body: JSON.stringify({ username, password, mode, device }) }),
  loginCaptcha: (loginId: string, value: string) =>
    req<any>("/api/auth/captcha", { method: "POST", body: JSON.stringify({ loginId, value }) }),
  loginStatus: (loginId: string, mode: "user" | "admin" = "user", device = "") =>
    req<any>("/api/auth/status", { method: "POST", body: JSON.stringify({ loginId, mode, device }) }),
  logout: () => req<{ ok: boolean }>("/api/auth/logout", { method: "POST", body: "{}" }),

  // ---- 普通用户扩展登录：手机验证码 / 扫码 ----
  smsStart: (phone: string, device = "") =>
    req<{ loginId: string }>("/api/auth/sms/start", { method: "POST", body: JSON.stringify({ phone, device, mode: "user" }) }),
  smsSend: (loginId: string, validate: string) =>
    req<{ ok: boolean }>("/api/auth/sms/send", { method: "POST", body: JSON.stringify({ loginId, validate }) }),
  smsCaptchaNew: () =>
    req<{ challengeId: string; imageUrl: string; targets: string[]; expiresIn: number }>(
      "/api/auth/sms/captcha/new", { method: "POST", body: "{}" }),
  smsCaptchaVerify: (challengeId: string, clicks: { x: number; y: number }[]) =>
    req<{ ok: boolean; validate?: string; error?: string; refresh?: boolean }>(
      "/api/auth/sms/captcha/verify", { method: "POST", body: JSON.stringify({ challengeId, clicks }) }),
  smsVerify: (loginId: string, code: string) =>
    req<{ ok: boolean }>("/api/auth/sms/verify", { method: "POST", body: JSON.stringify({ loginId, code }) }),
  qrStart: (device = "") =>
    req<{ loginId: string }>("/api/auth/qr/start", { method: "POST", body: JSON.stringify({ device, mode: "user" }) }),
  cancelLogin: (loginId: string) =>
    req<any>("/api/auth/cancel", { method: "POST", body: JSON.stringify({ loginId }) }),


  settingsSchema: () => req<any[]>("/api/settings/schema"),
  settings: () => req<{ adv: any }>("/api/settings"),
  settingsSave: (adv: any) => req<any>("/api/settings", { method: "PUT", body: JSON.stringify({ adv }) }),

  adminUsers: () => req<any[]>("/api/admin/users"),
  adminTasks: () => req<any[]>("/api/admin/tasks"),
  adminQueue: () => req<any[]>("/api/admin/queue"),
  adminConcurrency: () => req<{ poolSize: number; running: number }>("/api/admin/concurrency"),
  adminUserCourses: (id: number) => req<any[]>(`/api/admin/users/${id}/courses`),
  adminProgress: (id: number, courseKey: string) =>
    req<any>(`/api/admin/users/${id}/progress`, { method: "POST", body: JSON.stringify({ courseKey }) }),
  adminCreateForUser: (id: number, payload: any) =>
    req<any>(`/api/admin/users/${id}/tasks`, { method: "POST", body: JSON.stringify(payload) }),
  setConcurrency: (poolSize: number) =>
    req<any>("/api/admin/concurrency", { method: "PUT", body: JSON.stringify({ poolSize }) }),
  setPriority: (id: number, priority: number) =>
    req<any>(`/api/admin/tasks/${id}/priority`, { method: "PUT", body: JSON.stringify({ priority }) }),
  moveTask: (id: number, delta: number) =>
    req<any>(`/api/admin/tasks/${id}/move`, { method: "PUT", body: JSON.stringify({ delta }) }),
  setBanned: (id: number, banned: boolean) =>
    req<any>(`/api/admin/users/${id}/banned`, { method: "PUT", body: JSON.stringify({ banned }) }),
  setBans: (id: number, flags: string[]) =>
    req<any>(`/api/admin/users/${id}/bans`, { method: "PUT", body: JSON.stringify({ flags }) }),
  adminUserConfig: (id: number) => req<any>(`/api/admin/users/${id}/config`),
  setQuota: (id: number, quota: number) =>
    req<any>(`/api/admin/users/${id}/quota`, { method: "PUT", body: JSON.stringify({ quota }) }),

  // ---- 卡密 / 额度 / 任务限制 ----
  quotaMe: () => req<any>("/api/quota/me"),
  redeemCard: (code: string) =>
    req<any>("/api/quota/redeem", { method: "POST", body: JSON.stringify({ code }) }),
  adminRedeemConfig: () => req<{ enabled: boolean }>("/api/admin/redeem/config"),
  adminRedeemConfigSet: (enabled: boolean) =>
    req<any>("/api/admin/redeem/config", { method: "PUT", body: JSON.stringify({ enabled }) }),
  adminRedeemBatches: () => req<any[]>("/api/admin/redeem/batches"),
  adminRedeemCreateBatch: (payload: any) =>
    req<any>("/api/admin/redeem/batches", { method: "POST", body: JSON.stringify(payload) }),
  adminRedeemVoidBatch: (id: number) =>
    req<any>(`/api/admin/redeem/batches/${id}/void`, { method: "POST" }),
  adminRedeemCards: (params: { batchId?: number | ""; status?: string; code?: string }) => {
    const q = new URLSearchParams();
    if (params.batchId) q.set("batchId", String(params.batchId));
    if (params.status) q.set("status", params.status);
    if (params.code) q.set("code", params.code);
    return req<any[]>(`/api/admin/redeem/cards?${q.toString()}`);
  },
  adminRedeemDisableCard: (id: number) =>
    req<any>(`/api/admin/redeem/cards/${id}/disable`, { method: "POST" }),
  adminUserQuota: (id: number) => req<any>(`/api/admin/quota/users/${id}`),
  adminUserLimits: (id: number, payload: any) =>
    req<any>(`/api/admin/quota/users/${id}/limits`, { method: "PUT", body: JSON.stringify(payload) }),
  adminUserGrant: (id: number, payload: any) =>
    req<any>(`/api/admin/quota/users/${id}/grant`, { method: "POST", body: JSON.stringify(payload) }),
  adminUserDeduct: (id: number, payload: any) =>
    req<any>(`/api/admin/quota/users/${id}/deduct`, { method: "POST", body: JSON.stringify(payload) }),
  adminUserRefund: (id: number, payload: any) =>
    req<any>(`/api/admin/quota/users/${id}/refund`, { method: "POST", body: JSON.stringify(payload) }),
  adminTaskQuota: (id: number) => req<any[]>(`/api/admin/quota/tasks/${id}/details`)
  ,adminHealth: () => req<any>("/api/admin/health")
  ,quotaHideRedemption: (cardId: number) => req<any>(`/api/quota/redemptions/${cardId}`, { method: "DELETE" }),
  quotaHideLedger: (ledgerId: number) => req<any>(`/api/quota/ledger/${ledgerId}`, { method: "DELETE" }),
  adminRedeemDeleteBatch: (id: number) => req<any>(`/api/admin/redeem/batches/${id}`, { method: "DELETE" }),
  adminRedeemDeleteCard: (id: number) => req<any>(`/api/admin/redeem/cards/${id}`, { method: "DELETE" }),
  adminQuotaDeleteGrant: (id: number) => req<any>(`/api/admin/quota/grants/${id}`, { method: "DELETE" }),
  adminQuotaHideLedger: (id: number) => req<any>(`/api/admin/quota/ledger/${id}`, { method: "DELETE" }),
  adminQuotaDeleteLaunch: (id: number) => req<any>(`/api/admin/quota/launches/${id}`, { method: "DELETE" })
  ,adminRedeemDeleteAllBatches: () => req<any>("/api/admin/redeem/batches", { method: "DELETE" }),
  adminRedeemDeleteAllCards: (params?: { batchId?: number | ""; status?: string; code?: string }) => {
    const q = new URLSearchParams();
    if (params?.batchId) q.set("batchId", String(params.batchId));
    if (params?.status) q.set("status", params.status);
    if (params?.code) q.set("code", params.code);
    const qs = q.toString();
    return req<any>(`/api/admin/redeem/cards${qs ? "?" + qs : ""}`, { method: "DELETE" });
  }
};
