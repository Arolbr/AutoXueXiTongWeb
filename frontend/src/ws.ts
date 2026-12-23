import { token } from "./api";

/** 用 HTTP + X-Token 换一次性 ticket（不把 token 放进 URL）。 */
async function wsTicket(body: Record<string, any>): Promise<string> {
  const r = await fetch("/api/ws/ticket", {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Token": token() },
    body: JSON.stringify(body)
  });
  if (!r.ok) throw new Error("换 ticket 失败");
  return (await r.json()).ticket as string;
}

const MAX_RETRY = 5;   // 最多重连 5 次，之后停下等用户手动重试

export type WsHandler = (evt: any) => void;

/** 任务详情的事件流：带 token，服务端会校验「这条任务是不是你的」。 */

export function connectLogin(loginId: string, onEvent: (e: any) => void): () => void {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  const ws = new WebSocket(`${proto}://${location.host}/ws/login/${loginId}`);
  ws.onmessage = (e) => { try { onEvent(JSON.parse(e.data)); } catch { /* ignore */ } };
  return () => ws.close();
}

export type LiveState = "connecting" | "live" | "off";
/** @deprecated 旧名，保留兼容 */
export type AdminLiveState = LiveState;

/**
 * 带一次性 ticket 的长期通道：断线自动重连（指数退避，最长 15s）。
 * 用户端用它收「数据变了 / 你被封了」。URL 里只放一次性 ticket，绝不放长期 token。
 */
function openChannel(
  path: string,
  scope: "user" | "admin",
  onEvent: (e: any) => void,
  onState?: (s: LiveState) => void
): () => void {
  let closed = false;
  let ws: WebSocket | null = null;
  let retry = 0;
  let openedAt = 0;
  let timer: number | undefined;

  const open = async () => {
    if (closed) return;
    onState?.("connecting");
    let t = "";
    try {
      t = await wsTicket({ scope });
    } catch {
      if (!closed) onState?.("denied");
      return;
    }
    if (closed) return;
    const proto = location.protocol === "https:" ? "wss" : "ws";
    ws = new WebSocket(`${proto}://${location.host}${path}?ticket=${encodeURIComponent(t)}`);
    ws.onopen = () => { retry = 0; onState?.("live"); };
    ws.onmessage = (e) => { try { onEvent(JSON.parse(e.data)); } catch { /* ignore */ } };
    ws.onclose = (e) => {
      if (closed) return;
      const lived = openedAt ? Date.now() - openedAt : 0;
      if (lived >= 5000) retry = 0;      // 稳定过一段时间才算成功
      onState?.("off");
      if (retry >= MAX_RETRY) { closed = true; onState?.("denied"); return; }
      // 鉴权失败（token 过期 / 不是你的任务）就别重连了，否则只会无限刷
      if (e.code === 4401 || e.code === 4403) {
        closed = true;
        if (e.code === 4401) {
          // token 失效：让 App 直接退回登录页
          try {
            // 鉴权失败只停止重连，绝不登出（登出只能手动）
          } catch { /* ignore */ }
        }
        return;
      }
      const wait = Math.min(15000, 800 * Math.pow(2, retry++));
      timer = window.setTimeout(open, wait);
    };
    ws.onerror = () => { try { ws?.close(); } catch { /* ignore */ } };
  };

  open();
  return () => {
    closed = true;
    if (timer) window.clearTimeout(timer);
    try { ws?.close(); } catch { /* ignore */ }
  };
}

/** 管理端：只推「哪块数据变了」，收到后自行重新拉一次。 */

/** 用户端：目前只用来收 banned —— 管理员封号后立刻退回登录页。 */
export function connectUser(
  token: string,
  onEvent: (e: any) => void,
  onState?: (s: LiveState) => void
): () => void {
  // 注意：这条通道还会推 {"type":"change"}，不能把所有消息都当封禁
  void token;   // 保持旧调用签名兼容；实际用当前 token 走 /api/ws/ticket 换一次性票据
  return openChannel("/ws/user", "user", onEvent, onState);
}

export type WsState = "connecting" | "open" | "closed" | "denied";

/** 管理端通道：带自动重连 + 状态回调。 */
export function connectAdmin(
  onEvent: (e: any) => void,
  onState?: (s: WsState) => void,
  onOpen?: () => void
): () => void {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  let closed = false;
  let retry = 0;
  let openedAt = 0;
  let ws: WebSocket | null = null;
  let timer: number | undefined;

  const open = async () => {
    if (closed) return;
    onState?.("connecting");
    let t = "";
    try { t = await wsTicket({ scope: "admin" }); } catch { onState?.("denied"); return; }
    if (closed) return;
    ws = new WebSocket(`${proto}://${location.host}/ws/admin?ticket=${encodeURIComponent(t)}`);
    ws.onopen = () => { openedAt = Date.now(); onState?.("open"); onOpen?.(); };
    ws.onmessage = (e) => { try { onEvent(JSON.parse(e.data)); } catch { onEvent(e.data); } };
    ws.onclose = () => {
      if (closed) return;
      onState?.("closed");
      retry += 1;
      timer = window.setTimeout(open, Math.min(1000 * Math.pow(2, retry - 1), 10000));   // 1s,2s,3s…最多 6s
    };
    ws.onerror = () => { try { ws?.close(); } catch { /* ignore */ } };
  };

  open();
  return () => {
    closed = true;
    if (timer) window.clearTimeout(timer);
    try { ws?.close(); } catch { /* ignore */ }
  };
}

/** 任务通道：带自动重连 + 状态回调（进度条靠它，断了会静止）。 */
export function connectTask(
  taskId: number,
  onEvent: WsHandler,
  onState?: (s: WsState) => void
): () => void {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  let closed = false;
  let retry = 0;
  let openedAt = 0;
  let ws: WebSocket | null = null;
  let timer: number | undefined;

  const open = async () => {
    if (closed) return;
    onState?.("connecting");
    let t = "";
    try { t = await wsTicket({ scope: "task", taskId }); } catch { onState?.("denied"); return; }
    if (closed) return;
    ws = new WebSocket(`${proto}://${location.host}/ws/task/${taskId}?ticket=${encodeURIComponent(t)}`);
    ws.onopen = () => { openedAt = Date.now(); onState?.("open"); };
    ws.onmessage = (e) => { try { onEvent(JSON.parse(e.data)); } catch { /* ignore */ } };
    ws.onclose = (e) => {
      if (closed) return;
      const lived2 = openedAt ? Date.now() - openedAt : 0;
      if (lived2 >= 5000) retry = 0;
      onState?.("closed");
      if (retry >= MAX_RETRY) { closed = true; onState?.("denied"); return; }
      if (e.code === 4403) { onState?.("denied"); return; }   // 没权限，别刷屏重连
      retry = Math.min(retry + 1, 6);
      timer = window.setTimeout(open, 1000 * retry);
    };
    ws.onerror = () => { try { ws?.close(); } catch { /* ignore */ } };
  };

  open();
  return () => {
    closed = true;
    if (timer) window.clearTimeout(timer);
    try { ws?.close(); } catch { /* ignore */ }
  };
}
