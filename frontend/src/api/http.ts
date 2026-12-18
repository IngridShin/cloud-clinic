import { reactive } from "vue";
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
export class ApiError extends Error {
  constructor(
    public code: string,
    message: string,
    public status: number,
  ) {
    super(message);
  }
}
export async function api(
  path: string,
  method = "GET",
  body?: any,
  key?: string,
) {
  let res: Response;
  try {
    res = await fetch("/api/v1" + path, {
      method,
      headers: {
        Accept: "application/json",
        ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
        ...(auth.user?.token && path !== "/triage/semantic"
          ? { Authorization: "Bearer " + auth.user.token }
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
  if (!res.ok)
    throw new ApiError(
      doc.code,
      doc.data?.message || "请求未成功，请稍后重试。",
      res.status,
    );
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
export const fmt = (t: any) =>
  t
    ? new Intl.DateTimeFormat("zh-CN", {
        timeZone: "Asia/Shanghai",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        hour12: false,
      }).format(new Date(t))
    : "待咨询";
export const money = (n: any) =>
  n == null ? "待咨询" : "¥" + (Number(n) / 100).toFixed(2);
export function day(n: number) {
  const date = new Date(Date.now() + 8 * 3600000 + n * 86400000);
  return date.toISOString().slice(0, 10);
}
