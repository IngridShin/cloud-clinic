// 只格式化界面的北京时间。日期输入与 API 请求仍使用原有 ISO 值。
const dateLabel = new Intl.DateTimeFormat("zh-CN", { month: "long", day: "numeric", timeZone: "Asia/Shanghai" });
const fullDateLabel = new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "long", day: "numeric", timeZone: "Asia/Shanghai" });
const weekdayLabel = new Intl.DateTimeFormat("zh-CN", { weekday: "short", timeZone: "Asia/Shanghai" });
const clockLabel = new Intl.DateTimeFormat("zh-CN", { hour: "2-digit", minute: "2-digit", hourCycle: "h23", timeZone: "Asia/Shanghai" });

export function displayDate(value?: string, withYear = false) {
  if (!value) return "";
  const date = new Date(value + "T00:00:00+08:00");
  return Number.isNaN(date.getTime()) ? "" : (withYear ? fullDateLabel : dateLabel).format(date);
}
export function displayVisitTime(value?: string) {
  if (!value) return "—";
  // 与原 fmt 的 UTC 规则一致：MySQL 无时区的日期时间仍表示 UTC。
  const stamp = /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?$/.test(value)
    ? value.replace(" ", "T") + "Z"
    : value;
  const date = new Date(stamp);
  if (Number.isNaN(date.getTime())) return "—";
  return dateLabel.format(date) + "（" + weekdayLabel.format(date) + "）" + clockLabel.format(date);
}
