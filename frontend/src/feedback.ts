import { shallowRef } from "vue";
import { ApiError, isLoginNotice } from "./api/http";

export type FeedbackKind = "success" | "info" | "warning" | "error";
type Options = { title?: string; key?: string; afterClose?: () => void };
type Feedback = Options & { message: string; kind: FeedbackKind; key: string };
const queued: Feedback[] = [];
export const currentFeedback = shallowRef<Feedback | null>(null);

// 同一时间的相同回报只显示一次，关闭后有意重试仍可看到自己的新提示。
export function showFeedback(text: string, kind: FeedbackKind = "info", options: Options = {}) {
  const message = text.trim();
  if (!message) return;
  const key = options.key ?? message;
  if (currentFeedback.value?.key === key || queued.some((it) => it.key === key)) return;
  const entry = { ...options, message, kind, key };
  if (currentFeedback.value) queued.push(entry);
  else currentFeedback.value = entry;
}

export function showOperationError(error: unknown, suffix = "") {
  if (isLoginNotice(error)) return; // 此类 401 已交给专用会话弹窗。
  const message = (error instanceof Error ? error.message : String(error)) || "请求未成功，请稍后重试。";
  const code = error instanceof ApiError ? error.code : "";
  // 未拿到可靠回包不等于业务失败；原预约安全保护仍继续显示。
  const uncertain = code === "NETWORK" || code === "UNKNOWN";
  const title = uncertain ? "请求结果未确认" : code === "INVALID_LOGIN" ? "登录失败" : undefined;
  showFeedback(message + suffix, uncertain ? "warning" : "error", { key: message, title });
}

export function dismissFeedback() {
  const done = currentFeedback.value;
  currentFeedback.value = queued.shift() ?? null;
  done?.afterClose?.();
}
