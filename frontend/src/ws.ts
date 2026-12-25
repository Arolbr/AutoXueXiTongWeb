import { token } from "./api";

/** 用 HTTP + X-Token 换一次性 ticket（不把 token 放进 URL）。 */
async function wsTicket(body: Record<string, any>): Promise<string> {
  const r = await fetch("/api/ws/ticket", {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Token": token() },
    body: JSON.stringify(body)
  });
  if (!r.ok) {
    const err: any = new Error(r.status === 401 || r.status === 403 ? "登录状态无效或没有权限" : "换 ticket 失败");
    err.auth = r.status === 401 || r.status === 403;
    throw err;
  }
  return (await r.json()).ticket as string;
}

const MAX_RETRY = 5;            // 连续失败最多 5 次后进入 60s 低频恢复，不会高频刷请求
const MAX_BACKOFF = 15000;
const RECOVERY_DELAY = 60000;
const STABLE_MS = 5000;         // 连接稳定超过 5 秒才算成功，重置重试计数

export type WsHandler = (evt: any) => void;
export type LiveState = "connecting" | "live" | "off" | "denied";
/** @deprecated 旧名，保留兼容 */
export type AdminLiveState = LiveState;
export type WsState = "connecting" | "open" | "closed" | "denied";

type CoreState = "connecting" | "open" | "closed" | "denied";

interface CoreOpts {
  scope: "user" | "admin" | "task";
  taskId?: number;
  path: string;
  onEvent: (e: any) => void;
  onState?: (s: CoreState) => void;
  onOpen?: () => void;
}

/**
 * 所有长期 WebSocket 通道（用户 / 管理员 / 任务）共用的重连引擎：
 * - onopen 记录 openedAt=Date.now()，并重置 retry=0；
 * - 断线时若连接稳定超过 STABLE_MS 才重置重试计数；
 * - 指数退避 0.8s/1.6s/3.2s... 最长 15s；
 * - 4401/4403（鉴权/权限失败）和 ticket 接口 401/403 永久停止重连，绝不刷屏；
 * - 连续失败达到 MAX_RETRY 后暂停 60s 再低频恢复，并监听 window.online 立即重连（网络恢复可恢复）；
 * - 每次重连都重新换取一次性 ticket，不把长期 token 放进 URL。
 */
function connectCore(opts: CoreOpts): () => void {
  let closed = false;          // 用户主动关闭或鉴权失败
  let authDenied = false;
  let ws: WebSocket | null = null;
  let retry = 0;
  let openedAt = 0;
  let connecting = false;
  let timer: number | undefined;

  const clearTimer = () => { if (timer) { window.clearTimeout(timer); timer = undefined; } };
  const schedule = (delay: number) => {
    if (closed) return;
    clearTimer();
    timer = window.setTimeout(open, delay);
  };
  const retryLater = () => {
    if (closed) return;
    if (retry >= MAX_RETRY) {
      retry = 0;
      opts.onState?.("closed");
      schedule(RECOVERY_DELAY);
      return;
    }
    const wait = Math.min(MAX_BACKOFF, 800 * Math.pow(2, retry));
    retry += 1;
    schedule(wait);
  };

  const open = async () => {
    if (closed || connecting) return;
    connecting = true;
    opts.onState?.("connecting");
    let t = "";
    try {
      t = await wsTicket({ scope: opts.scope, ...(opts.scope === "task" ? { taskId: opts.taskId } : {}) });
    } catch (e: any) {
      connecting = false;
      if (closed) return;
      if (e?.auth) {
        authDenied = true;
        closed = true;
        opts.onState?.("denied");
        return;
      }
      opts.onState?.("closed");
      retryLater();
      return;
    }
    if (closed) { connecting = false; return; }
    const proto = location.protocol === "https:" ? "wss" : "ws";
    try {
      ws = new WebSocket(`${proto}://${location.host}${opts.path}?ticket=${encodeURIComponent(t)}`);
    } catch {
      connecting = false;
      opts.onState?.("closed");
      retryLater();
      return;
    }
    connecting = false;
    ws.onopen = () => {
      openedAt = Date.now();
      retry = 0;
      opts.onState?.("open");
      opts.onOpen?.();
    };
    ws.onmessage = (e) => {
      try { opts.onEvent(JSON.parse(e.data)); } catch { /* ignore non-JSON */ }
    };
    ws.onclose = (e) => {
      ws = null;
      if (closed) return;
      const lived = openedAt ? Date.now() - openedAt : 0;
      openedAt = 0;
      if (e.code === 4401 || e.code === 4403) {
        authDenied = true;
        closed = true;
        opts.onState?.("denied");
        return;
      }
      if (lived >= STABLE_MS) retry = 0;   // 稳定过一段时间才算成功，重置退避计数
      opts.onState?.("closed");
      retryLater();
    };
    ws.onerror = () => {
      try { ws?.close(); } catch { /* ignore */ }
    };
  };

  const onOnline = () => {
    if (closed || authDenied) return;
    clearTimer();
    retry = 0;
    if (!ws) schedule(100);
  };
  window.addEventListener("online", onOnline);

  open();
  return () => {
    closed = true;
    clearTimer();
    window.removeEventListener("online", onOnline);
    try { ws?.close(); } catch { /* ignore */ }
    ws = null;
  };
}

/** 登录过程中的短连接：不需要重连（登录会话由轮询兜底）。 */
export function connectLogin(loginId: string, wsTicket: string, onEvent: (e: any) => void): () => void {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  const ws = new WebSocket(`${proto}://${location.host}/ws/login/${encodeURIComponent(loginId)}?ticket=${encodeURIComponent(wsTicket || "")}`);
  ws.onmessage = (e) => { try { onEvent(JSON.parse(e.data)); } catch { /* ignore */ } };
  return () => ws.close();
}

/** 用户实时通道：对外保持旧状态名 live/off 兼容。 */
export function connectUser(
  token: string,
  onEvent: (e: any) => void,
  onState?: (s: LiveState) => void
): () => void {
  void token;   // 保持旧调用签名兼容；实际用当前 token 走 /api/ws/ticket 换一次性票据
  return connectCore({
    scope: "user",
    path: "/ws/user",
    onEvent,
    onState: (s) => {
      if (!onState) return;
      if (s === "open") onState("live");
      else if (s === "closed") onState("off");
      else onState(s);
    },
  });
}

/** 管理端通道：带自动重连 + 状态回调。 */
export function connectAdmin(
  onEvent: (e: any) => void,
  onState?: (s: WsState) => void,
  onOpen?: () => void
): () => void {
  return connectCore({ scope: "admin", path: "/ws/admin", onEvent, onState, onOpen });
}

/** 任务通道：带自动重连 + 状态回调（进度条靠它，断了会静止）。 */
export function connectTask(
  taskId: number,
  onEvent: WsHandler,
  onState?: (s: WsState) => void
): () => void {
  return connectCore({ scope: "task", taskId, path: `/ws/task/${taskId}`, onEvent, onState });
}
