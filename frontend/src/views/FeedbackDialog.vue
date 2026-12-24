<script setup>
import { onMounted, onBeforeUnmount, ref, watch } from "vue";
import { currentFeedback, dismissFeedback, showFeedback } from "../feedback";
import { openNativeDialog, releaseNativeDialog } from "../native-dialog";

const dialog = ref(null);
const titles = { success: "操作完成", info: "操作提示", warning: "请核对", error: "操作未完成" };
watch(currentFeedback, (notice) => {
  if (notice) openNativeDialog(dialog.value);
}, { flush: "post" });
onMounted(() => { if (currentFeedback.value) openNativeDialog(dialog.value); });

// 原生的 required / min / max 等仍阻止提交；只统一提示方式，一次聚焦第一个无效项。
let invalidTimer;
function handleInvalid(event) {
  const field = event.target;
  if (!(field instanceof HTMLInputElement || field instanceof HTMLSelectElement ||
      field instanceof HTMLTextAreaElement) || !field.form || !field.closest("#app")) return;
  event.preventDefault();
  if (invalidTimer !== undefined) return;
  invalidTimer = window.setTimeout(() => {
    invalidTimer = undefined;
    if (!field.isConnected || field.validity.valid) return;
    const label = field.labels?.[0]?.cloneNode(true);
    label?.querySelectorAll("input, select, textarea, button, small, [aria-hidden='true']").forEach((n) => n.remove());
    const name = (field.getAttribute("aria-label") || label?.textContent || "").trim().replace(/\s+/g, " ");
    const target = name ? `「${name}」` : "当前字段";
    const { valueMissing, rangeUnderflow, rangeOverflow } = field.validity;
    const message = valueMissing ? `请${field instanceof HTMLSelectElement ? "选择" : "填写"}${target}。`
      : rangeUnderflow && field.getAttribute("min") ? `${target}不能小于 ${field.getAttribute("min")}。`
      : rangeOverflow && field.getAttribute("max") ? `${target}不能大于 ${field.getAttribute("max")}。`
      : `${target}的值不符合要求，请检查后重试。`;
    showFeedback(message, "warning", {
      title: "请检查表单", key: "invalid-form",
      afterClose: () => { if (field.isConnected) field.focus(); },
    });
  }, 0);
}
onMounted(() => document.addEventListener("invalid", handleInvalid, true));
onBeforeUnmount(() => {
  document.removeEventListener("invalid", handleInvalid, true);
  window.clearTimeout(invalidTimer);
  releaseNativeDialog(dialog.value);
});
</script>

<template>
  <dialog ref="dialog" class="clinic-feedback-dialog" role="alertdialog" aria-modal="true"
    aria-labelledby="clinic-feedback-title" aria-describedby="clinic-feedback-message"
    @close="dismissFeedback">
    <template v-if="currentFeedback">
      <div class="clinic-feedback-heading">
        <span aria-hidden="true">{{ currentFeedback.kind === 'success' ? "✓" : currentFeedback.kind === 'info' ? "i" : "!" }}</span>
        <h2 id="clinic-feedback-title">{{ currentFeedback.title || titles[currentFeedback.kind] }}</h2>
      </div>
      <p id="clinic-feedback-message">{{ currentFeedback.message }}</p>
      <div class="clinic-feedback-actions">
        <button type="button" autofocus @click="dialog?.close()">知道了</button>
      </div>
    </template>
  </dialog>
</template>

<style scoped>
.clinic-feedback-dialog { position:fixed; inset:0; margin:auto; width:min(420px,calc(100% - 32px)); max-height:calc(100dvh - 32px); overflow:auto; padding:24px; border:1px solid var(--line); border-radius:6px; background:#fff; color:var(--text); box-shadow:0 12px 48px rgb(31 35 41 / 18%); }
.clinic-feedback-dialog::backdrop { background:rgb(31 35 41 / 38%); }
.clinic-feedback-heading { display:flex; align-items:center; gap:12px; }
.clinic-feedback-heading span { display:grid; place-items:center; flex:0 0 32px; height:32px; border-radius:50%; background:var(--primary-tint); color:var(--primary); font-size:20px; font-weight:700; }
#app .clinic-feedback-dialog h2 { margin:0; font-size:20px; }
#app .clinic-feedback-dialog p { margin:12px 0 0; font-size:14px; line-height:1.65; white-space:pre-wrap; overflow-wrap:anywhere; }
.clinic-feedback-actions { display:flex; justify-content:flex-end; margin-top:24px; }
#app .clinic-feedback-dialog button { color:#fff; background:var(--primary); border-color:var(--primary); }
#app .clinic-feedback-dialog button:hover { color:#fff; background:var(--text); border-color:var(--text); }
</style>
