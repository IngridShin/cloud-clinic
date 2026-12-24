<script setup>
import "../clinical-workspace-v11.css";
import { ref } from "vue";
import { api, auth, money, fmt, isLoginNotice } from "../api/http";
const campus = ref("east"),
  date = ref(new Date(Date.now() + 8 * 3600e3).toISOString().slice(0, 10)),
  totals = ref(null),
  refId = ref(""),
  audit = ref(null),
  busy = ref(false),
  err = ref("");
async function run(kind) {
  // 读失败与真实的零记录不同；先清掉旧读数再显示错误和重试入口。
  if (busy.value) return;
  busy.value = true;
  err.value = "";
  try {
    if (kind === "audit") {
      audit.value = null;
      audit.value = (
        await api(
          "/outpatient/audit?ref=" + encodeURIComponent(refId.value.trim()),
        )
      ).items;
    } else {
      totals.value = null;
      totals.value = await api(
        "/outpatient/reconciliation?campus=" +
          encodeURIComponent(campus.value) +
          "&day=" +
          encodeURIComponent(date.value),
      );
    }
  } catch (e) {
    if (!isLoginNotice(e)) err.value = (e.message || String(e)) + " 请重试查询。";
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <details class="panel cw-report">
    <summary><b>挂号费核对与岗位审计</b></summary>
    <p>按院区及登记日（北京时间）统计，金额只含模拟挂号费。</p>
    <form class="fields" @submit.prevent="run('totals')">
      <label
        >统计院区<select v-model="campus">
          <option value="east">东院区</option>
          <option value="west">西院区</option>
        </select></label
      ><label>登记日期<input type="date" v-model="date" required /></label
      ><button :disabled="busy">查询当日核对数</button>
    </form>
    <p v-if="totals && Number(totals.visits) === 0">当日暂无登记记录。</p>
    <div v-if="totals" data-testid="daily" class="cw-report-totals" aria-label="当日核对结果">
      <div><span>业务量</span><b>就诊 {{ totals.visits }} 次；收费 {{ totals.receipts }} 笔</b></div>
      <div><span>模拟挂号费</span><b>{{ money(totals.amountCents) }}</b></div>
      <div><span>执行情况</span><b>已执行单据 {{ totals.completedOrders }} 张</b></div>
    </div>
    <template v-if="auth.user?.role === 'STAFF'"
      ><p>审计只显示操作、岗位与结果，不记录病历或执行文本。</p>
      <form class="fields" @submit.prevent="run('audit')">
        <label
          >审计业务编号<input v-model="refId" required maxlength="80" /></label
        ><button :disabled="busy">查询岗位审计</button>
      </form>
      <p v-if="audit && !audit.length">暂无该编号的审计记录。</p>
      <p v-for="(r, i) in audit" :key="i" class="cw-audit-entry">
        {{ fmt(r.time) }} · {{ r.account }} / {{ r.role }} · {{ r.action }} ·
        {{ r.ref }} · {{ r.outcome === "SUCCESS" ? "成功" : "拒绝" }}（{{
          r.code
        }}）
      </p></template
    >
    <p v-if="err" class="warn" role="status">{{ err }}</p>
  </details>
</template>
