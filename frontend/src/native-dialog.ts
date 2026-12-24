// 排班回执、会话提示和通用操作提示共用原生模态层。当前弹窗先读完；从未叠放。
const waiting: { dialog: HTMLDialogElement; priority: number }[] = [];
let active: HTMLDialogElement | null = null;

function presentNext() {
  if (active?.isConnected) return;
  active = null;
  while (waiting.length) {
    const { dialog } = waiting.shift()!;
    if (!dialog.isConnected || dialog.open) continue;
    active = dialog;
    dialog.addEventListener("close", () => {
      if (active === dialog) active = null;
      queueMicrotask(presentNext);
    }, { once: true });
    dialog.showModal();
    return;
  }
}

export function openNativeDialog(dialog: HTMLDialogElement | null, priority = 0) {
  if (!dialog?.isConnected || dialog === active || dialog.open ||
      waiting.some((entry) => entry.dialog === dialog)) return;
  waiting.push({ dialog, priority });
  // 已经显示的提示不会被抢占；有空位时先展示排队中的会话和关键业务回执。
  waiting.sort((a, b) => b.priority - a.priority);
  presentNext();
}

export function releaseNativeDialog(dialog: HTMLDialogElement | null) {
  if (!dialog) return;
  const index = waiting.findIndex((entry) => entry.dialog === dialog);
  if (index >= 0) waiting.splice(index, 1);
  if (active !== dialog) return;
  if (dialog.open) dialog.close();
  active = null;
  queueMicrotask(presentNext);
}
