export interface Task {
  id: number; account: string; status: string; proxy?: string;
  errorCode?: string; errorMsg?: string; createdAt?: string; finishedAt?: string;
}

export function isAdminMode(): boolean { return localStorage.getItem("mode") === "admin"; }

export function token(): string {
  const primary = localStorage.getItem(isAdminMode() ? "admin_token" : "token") || "";
  if (primary) return primary;
  // 兼容旧版登录（只写过 token）：管理员模式下没有 admin_token 就退回普通 token
  return localStorage.getItem("admin_token") || localStorage.getItem("token") || "";
}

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
  const headers: Record<string, string> = { "Content-Type": "application/json" };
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
      msg = msg || "未登录或会话过期";
      // 会话失效就当场退回登录页，别让用户对着满屏报错自己找「退出」
      const tk = token();
      if (tk) {
        try {
          window.dispatchEvent(new CustomEvent("superstar:expired", { detail: msg }));
          window.dispatchEvent(new Event("ss:kicked"));
        } catch { /* ignore */ }
      }
    }
    throw new Error(msg || `请求失败（HTTP ${r.status}）`);
  }
  return r.json() as Promise<T>;
}

export const api = {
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

  login: (username: string, password: string, mode: "user" | "admin" = "user") =>
    req<{ loginId: string }>("/api/auth/login", { method: "POST", body: JSON.stringify({ username, password, mode }) }),
  loginCaptcha: (loginId: string, value: string) =>
    req<any>("/api/auth/captcha", { method: "POST", body: JSON.stringify({ loginId, value }) }),
  loginStatus: (loginId: string, mode: "user" | "admin" = "user") =>
    req<any>("/api/auth/status", { method: "POST", body: JSON.stringify({ loginId, mode }) }),


  settingsSchema: () => req<any[]>("/api/settings/schema"),
  settings: () => req<{ adv: any }>("/api/settings"),
  settingsSave: (adv: any) => req<any>("/api/settings", { method: "PUT", body: JSON.stringify({ adv }) }),

  adminUsers: () => req<any[]>("/api/admin/users"),
  adminTasks: () => req<any[]>("/api/admin/tasks"),
  adminQueue: () => req<any[]>("/api/admin/queue"),
  adminConcurrency: () => req<{ poolSize: number; running: number }>("/api/admin/concurrency"),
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
    req<any>(`/api/admin/users/${id}/quota`, { method: "PUT", body: JSON.stringify({ quota }) })
};
