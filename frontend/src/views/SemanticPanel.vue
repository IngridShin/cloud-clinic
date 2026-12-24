<script setup>
import { showFeedback } from "../feedback";
import { ref, watch } from "vue";
import { api } from "../api/http";
defineProps({ lookupPending: Boolean });
const emit = defineEmits(["choose", "manual"]);
const text = ref(""),
  result = ref(null),
  busy = ref(false);
// 每次改动输入就增加修订号。较早的请求即使后来成功，也不能把旧建议覆盖到新输入上。
let revision = 0;
watch(
  text,
  () => {
    revision++;
    result.value = null;
  },
  { flush: "sync" },
);
// 接口可以正常返回“未推荐”。这是允许回退的业务结果，不是自动选择一个兜底科室。
async function suggest() {
  if (busy.value) return;
  if (!text.value.trim()) {
    showFeedback("请填写虚构的演示描述。", "warning");
    return;
  }
  const current = revision;
  busy.value = true;
  result.value = null;
  try {
    const r = await api("/triage/semantic", "POST", {
      text: text.value.trim(),
    });
    if (current !== revision) return;
    result.value = r;
    if (r.status === "MATCH") {
      showFeedback("已找到候选科室。请核对后自行选择，不会自动预约。", "success", { title: "匹配完成" });
    } else if (r.status === "FALLBACK") {
      showFeedback(r.fallback || "请手动选择科室，或咨询院区服务台。", "warning", { title: "暂未推荐科室" });
    }
  } catch (e) {
    if (current === revision)
      showFeedback(
        e.status === 400 ? e.message : "AI 服务暂不可用。请手动选科、使用原标签，或咨询院区服务台。", "error",
        { title: "未能匹配科室" },
      );
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <details class="semantic-panel" data-testid="ai-triage">
    <summary class="semantic-trigger" aria-label="AI 辅助选科"><span class="when-shut">输入就诊描述</span><span class="when-open">AI 辅助选科 · 收起</span> <span aria-hidden="true">↗</span></summary>
    <p>
      只匹配当前已发布的演示标签，不作诊断、不自动预约。请勿输入姓名、联系方式或真实病历。
    </p>
    <form class="fields" @submit.prevent="suggest">
      <label
        >虚构的就诊描述<input
          v-model="text"
          maxlength="500"
          required
          autocomplete="off"
          placeholder="例如：上次来过，这回想再约一次"
      /></label>
      <button class="ghost" :disabled="busy || !text.trim()">
        {{ busy ? "正在匹配…" : "匹配演示标签" }}
      </button>
    </form>
    <div aria-live="polite" :aria-busy="busy">
      <p v-if="result?.status === 'FALLBACK'" class="empty-state">
        未推荐科室：{{ result.fallback }}
      </p>
      <template v-if="result?.status === 'MATCH'">
        <article v-for="m in result.items" :key="m.departmentId" class="sub">
          <h3>{{ m.name }}</h3>
          <p>
            语义标签：{{ m.matched.join("、") }}。规则理由：{{
              m.reasons.join("；")
            }}。
          </p>
          <p>接诊范围：{{ m.scope }}</p>
          <button
            type="button"
            class="ghost"
            :disabled="lookupPending"
            @click="emit('choose', m.departmentId)"
          >
            确认科室并查号
          </button>
        </article>
        <small
          >已发布规则：{{ result.version }}。以上仅为候选，尚未预约。</small
        >
      </template>
    </div>
    <button type="button" class="ghost" @click="emit('manual')">
      手动选择科室
    </button>
  </details>
</template>
