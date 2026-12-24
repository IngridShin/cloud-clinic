<script setup>
import "../clinical-workspace-v11.css";
import { ref, onMounted } from "vue";
import { api, fmt, isLoginNotice } from "../api/http";
const props = defineProps({ visit: Object, registrar: Boolean });
const rows = ref([]),
  q = ref(""),
  dept = ref(""),
  reason = ref(""),
  pid = ref(""),
  chosenDept = ref(""),
  selected = ref(null),
  deps = ref([]),
  busy = ref(false),
  note = ref(""),
  failed = ref(false),
  loaded = ref(false);
const base = "/outpatient/transfers";
// 一次只提交一个页面操作；失败保留输入，方便更正身份或科室后重试。
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  failed.value = false;
  note.value = "";
  try {
    await fn();
  } catch (e) {
    if (isLoginNotice(e)) return;
    failed.value = true;
    note.value = (e.message || String(e)) + " 可重试查询。";
  } finally {
    busy.value = false;
  }
}
async function read() {
  // 首次申请响应丢失时还不知道申请号，医生始终能用原就诊号找回，而不是再建申请。
  loaded.value = false;
  rows.value = [];
  selected.value = null;
  const key = props.registrar ? q.value.trim() : props.visit.visitId;
  rows.value = (await api(base + "?q=" + encodeURIComponent(key))).items;
  loaded.value = true;
}
// 医生端只提交来源就诊、原因和目标科室；申请人及实际就诊人由后端关联。
async function apply() {
  await api(
    "/outpatient/visits/" +
      encodeURIComponent(props.visit.visitId) +
      "/transfer",
    "POST",
    { targetDept: dept.value, reason: reason.value.trim() },
  );
  await read();
  note.value = "转住院申请已保存。";
}
// 确认后不在浏览器自行设置“已入院”；重读服务端保存的住院号作为成功凭据。
async function admit() {
  const refId = selected.value.requestId;
  await api(base + "/" + encodeURIComponent(refId) + "/admit", "POST", {
    patientId: pid.value.trim(),
    targetDept: chosenDept.value,
  });
  q.value = refId;
  await read();
  note.value = "入院登记成功，可按原申请号回查。";
}
function select(row) {
  selected.value = row;
  pid.value = "";
  chosenDept.value = "";
}
onMounted(() =>
  run(async () => {
    deps.value = (await api("/departments")).items;
    await read();
  }),
);
</script>
<template>
  <section class="panel transfer cw-transfer" :class="{'cw-admission': registrar}">
    <header class="cw-transfer-head">
    <component :is="registrar ? 'h2' : 'h3'">{{ registrar ? "入院登记工作台" : "转住院与办理状态" }}</component>
    <p class="meta">
      {{
        registrar
          ? "仅显示本岗位院区的申请；核对就诊人及拟入科室后登记。"
          : "本次门诊可发起一份申请。结诊不撤销已提交的申请。"
      }}
    </p>
    </header>
    <form v-if="registrar" class="fields cw-transfer-filter" @submit.prevent="run(read)">
      <label
        >就诊号或申请号<input
          v-model="q"
          maxlength="48"
          placeholder="留空查看本院区队列"
      /></label>
      <button :disabled="busy">查询入院申请</button>
    </form>
    <button v-else class="ghost" :disabled="busy" @click="run(read)">
      刷新住院状态
    </button>
    <p v-if="note" role="status" :class="failed ? 'warn' : 'notice'">
      {{ note }}
    </p>
    <div v-if="registrar" class="cw-section-head">
      <h3>本院区申请队列</h3><span v-if="loaded" class="cw-count">{{ rows.length }} 条</span>
    </div>
    <p v-if="!loaded && busy" class="cw-empty-state" role="status">正在读取申请…</p>
    <p v-if="loaded && !rows.length" class="cw-empty-state">暂无匹配的住院申请。</p>
    <form
      v-if="
        !registrar && loaded && !rows.length && visit.chart && !visit.closedAt
      "
      class="sub fields"
      @submit.prevent="run(apply)"
    >
      <label
        >拟入科室<select aria-label="拟入科室" required v-model="dept">
          <option value="" disabled>请选择</option>
          <option
            v-for="d in deps"
            :key="d.departmentId"
            :value="d.departmentId"
          >
            {{ d.name }}
          </option>
        </select></label
      >
      <label
        >虚构转住院原因<input
          required
          maxlength="240"
          v-model="reason" /></label
      ><button class="ghost" :disabled="busy">提交转住院申请</button>
    </form>
    <div v-for="r in rows" :key="r.requestId" class="sub transfer-row">
      <div class="cw-transfer-row-head"><b>{{ r.targetName }}</b><span class="op-state">{{ r.state === "PENDING" ? "待登记" : "已入院" }}</span></div>
      <dl class="cw-facts">
        <div><dt>就诊人</dt><dd>{{ r.patientId }}</dd></div>
        <div><dt>申请人</dt><dd>{{ r.requestedBy }}</dd></div>
        <div><dt>申请号</dt><dd data-testid="transfer-id">{{ r.requestId }}</dd></div>
        <div><dt>就诊号</dt><dd>{{ r.visitId }}</dd></div>
      </dl>
      <p class="cw-transfer-note">申请原因：{{ r.reason }}</p>
      <p v-if="r.admissionId" class="cw-reference">
        住院号：<b data-testid="admission-id">{{ r.admissionId }}</b><br />登记：{{ r.registeredBy }} · {{ fmt(r.registeredAt) }}
      </p>
      <button
        v-if="registrar && r.state === 'PENDING'"
        :disabled="busy"
        class="ghost" :aria-expanded="selected?.requestId===r.requestId" @click="select(r)"
      >
        核对本申请
      </button>
      <form
        v-if="
          registrar &&
          selected?.requestId === r.requestId &&
          r.state === 'PENDING'
        "
        class="fields cw-confirm-admission"
        @submit.prevent="run(admit)"
      >
        <label
          >核对就诊人编号<input v-model="pid" required maxlength="48"
        /></label>
        <label
          >核对拟入科室<select
            aria-label="核对拟入科室"
            v-model="chosenDept"
            required
          >
            <option value="" disabled>请选择</option>
            <option :value="r.targetDept">{{ r.targetName }}</option>
          </select></label
        >
        <button :disabled="busy">确认入院登记</button>
      </form>
    </div>
  </section>
</template>
<style scoped>
.transfer {
  overflow-wrap: anywhere;
  margin: 12px 0;
}
.transfer .fields {
  display: flex;
  align-items: end;
  flex-wrap: wrap;
  gap: 10px;
}
.transfer label {
  min-width: 0;
  max-width: 100%;
}
.transfer input,
.transfer select {
  max-width: 100%;
  box-sizing: border-box;
}
</style>
