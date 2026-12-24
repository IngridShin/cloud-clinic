import { computed, reactive, shallowRef } from "vue";
// 本项目给 sessionStorage 的键统一加前缀，退出时只清理本 Demo 的数据，不动同站点的其他应用。
const ns = "cloud-clinic-v1:";
export function read(k: string) {
  try {
    return JSON.parse(sessionStorage.getItem(ns + k) || "null");
  } catch {
    return null;
  }
}
export function save(k: string, v: any) {
  if (v == null) sessionStorage.removeItem(ns + k);
  else sessionStorage.setItem(ns + k, JSON.stringify(v));
}
export function clear() {
  for (const k of Object.keys(sessionStorage))
    if (k.startsWith(ns)) sessionStorage.removeItem(k);
}
export const auth = reactive({
  user: read("auth"),
  patient: read("patient") || "",
  pending: read("pending"),
});
// 所有页面共用一个登录提示。记录已提示的令牌，不清除原账号或待核实操作；
// 同一过期会话的并发请求不会重复弹窗，重新登录后新令牌自然恢复。
const warnedToken = shallowRef<string>();
export const needsRelogin = computed(() => !!auth.user?.token && auth.user.token === warnedToken.value);
export const loginNotice = shallowRef<{ expired: boolean; message: string } | null>(null);
export class ApiError extends Error {
  constructor(
    public code: string,
    message: string,
    public status: number,
    public shownByLoginDialog = false,
  ) {
    super(message);
  }
}
export const isLoginNotice = (error: unknown): boolean =>
  error instanceof ApiError && error.shownByLoginDialog;
/**
 * 统一请求 /api/v1，解开服务端的 data 回执。收到业务拒绝与没收到响应是两件事：后者不能断言操作未生效。
 *
 * @param path 以 / 开头的业务路径，不含 /api/v1 前缀
 * @param method HTTP 方法；未指定时为 GET
 * @param body 可选 JSON 请求体；读取目录等操作无需传入
 * @param key 可选操作标识；同一笔预约写入发生网络重试时复用
 * @returns 服务端成功回执中的 data；网络中断或服务端拒绝时抛出 ApiError
 */
export async function api(
  path: string,
  method = "GET",
  body?: any,
  key?: string,
) {
  // 收到迟到的 401 时，不能为已被替换的旧会话提示重新登录。
  const token = auth.user?.token;
  let res: Response;
  try {
    res = await fetch("/api/v1" + path, {
      method,
      headers: {
        Accept: "application/json",
        ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
        // 语义辅助只接收虚构描述，不发送当前账号的登录令牌。其余受保护接口从会话令牌识别操作者。
        ...(token && path !== "/triage/semantic"
          ? { Authorization: "Bearer " + token }
          : {}),
        ...(key ? { "Idempotency-Key": key } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(12000),
    });
  } catch {
    throw new ApiError("NETWORK", "连接中断，结果仍未知。", 0);
  }
  let doc: any;
  try {
    doc = await res.json();
  } catch {
    throw new ApiError("UNKNOWN", "未收到可识别的结果。", 0);
  }
  if (!res.ok) {
    const message = doc.data?.message || "请求未成功，请稍后重试。";
    // 错误口令、权限不足、主动退出及不携带会话的 AI 接口不属于会话失效。
    const showLogin = res.status === 401 && doc.code === "LOGIN_REQUIRED" &&
      !(path === "/sessions" && method === "DELETE") && path !== "/triage/semantic";
    if (showLogin && token === auth.user?.token && (!token || warnedToken.value !== token)) {
      if (token) warnedToken.value = token;
      loginNotice.value ??= { expired: !!token, message };
    }
    // 仍抛原错误，保留调用方处理拒绝、待核实和失败结果的行为。
    throw new ApiError(doc.code, message, res.status, showLogin);
  }
  return doc.data;
}
export function query(p: Record<string, any>) {
  const q = new URLSearchParams();
  for (let [k, v] of Object.entries(p)) {
    if (v === null || v === undefined || v === "") continue;
    if (Array.isArray(v)) v.forEach((x) => q.append(k, x));
    else q.append(k, String(v));
  }
  return "?" + q;
}
/** 先保存本次意图，再发请求。即使页面中途刷新，仍能凭原账号、请求内容和操作键查询，而不是重新挂号。 */
export async function operation(path: string, body: any) {
  if (auth.pending) throw new Error("上一笔操作尚未核实，请先查询原键。");
  const p = {
    path,
    body,
    key: crypto.randomUUID(),
    accountId: auth.user.accountId,
  };
  auth.pending = p;
  save("pending", p);
  return replay();
}
/** 重试同一意图，不产生新键。明确的业务拒绝可以结束；网络结果未知时保留待核实状态。 */
export async function replay() {
  const p = auth.pending;
  if (!p || p.accountId !== auth.user?.accountId)
    throw new Error("无可核实的操作");
  try {
    const v = await api(p.path, "POST", p.body, p.key);
    finish();
    return v;
  } catch (e) {
    if (
      e instanceof ApiError &&
      e.status >= 400 &&
      e.status < 500 &&
      ![401, 404, 408, 429].includes(e.status) &&
      e.code !== "KEY_CONFLICT"
    )
      finish();
    throw e;
  }
}
export function finish() {
  auth.pending = null;
  save("pending", null);
}
// MySQL DATETIME 的原始 UTC 时间可能不带 Z；不要让浏览器把它误读为本机时区。
const utcDate = (t: any) =>
  new Date(
    typeof t === "string" &&
    /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?$/.test(t)
      ? t.replace(" ", "T") + "Z"
      : t,
  );
export const fmt = (t: any) =>
  t
    ? new Intl.DateTimeFormat("zh-CN", {
        timeZone: "Asia/Shanghai",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        hour12: false,
      }).format(utcDate(t))
    : "待咨询";
// 后端以整数“分”传金额，避免小数累计误差；这里才除以 100，作为“元”展示。
export const money = (n: any) =>
  n == null ? "待咨询" : "¥" + (Number(n) / 100).toFixed(2);
export function day(n: number) {
  const date = new Date(Date.now() + 8 * 3600000 + n * 86400000);
  return date.toISOString().slice(0, 10);
}
