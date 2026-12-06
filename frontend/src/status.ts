export const STATUS_TEXT: Record<string, string> = {
  RUNNING: "运行中",
  DONE: "完成",
  STOPPED: "中断",
  FAILED: "失败",
  PENDING: "等待中"
};

export const STATUS_CLASS: Record<string, string> = {
  RUNNING: "st-running",
  DONE: "st-done",
  STOPPED: "st-stopped",
  FAILED: "st-failed",
  PENDING: "st-pending"
};

export function statusText(s: string): string { return STATUS_TEXT[s] || s; }
export function statusClass(s: string): string { return STATUS_CLASS[s] || "st-pending"; }
