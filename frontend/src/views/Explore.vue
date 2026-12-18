<script setup>
import { ref, watch } from "vue";
import SemanticPanel from "./SemanticPanel.vue";
import { api, query, auth, money, fmt } from "../api/http";
const p = defineProps([
    "filters",
    "deps",
    "docs",
    "slots",
    "full",
    "lookupPending",
  ]),
  emit = defineEmits(["department", "select", "login", "aiChoose", "aiManual"]);
const text = ref(""),
  matches = ref(null),
  compareIds = ref([]),
  comparison = ref([]),
  changes = ref(["date"]),
  alts = ref(null),
  note = ref(""),
  busy = ref(false);
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  note.value = "";
  try {
    await fn();
  } catch (e) {
    note.value = e.message;
  } finally {
    busy.value = false;
  }
}
watch(
  () => p.filters.departmentId,
  () => {
    compareIds.value = [];
    comparison.value = [];
    alts.value = null;
  },
);
watch(
  () => p.full?.slotId,
  () => {
    alts.value = null;
    note.value = "";
  },
);
// 这里是按原词/标签的规则入口；自然语言辅助由 SemanticPanel 调用另一个只读接口。
async function triage() {
  matches.value = await api("/triage", "POST", { text: text.value });
}
async function compare() {
  if (compareIds.value.length < 2)
    throw new Error("请选择同科的至少两位医生。");
  comparison.value = (
    await api(
      "/comparisons" + query({ ...p.filters, doctorIds: compareIds.value }),
    )
  ).items;
}
async function alternatives() {
  if (!changes.value.length) throw new Error("请先选择允许调整的条件。");
  alts.value = await api(
    "/alternatives" +
      query({ ...p.filters, slotId: p.full.slotId, relax: changes.value }),
  );
}
// 订阅只是登记提醒条件，没有抢到号，也不产生预约；收到通知时仍需实时查号。
async function reserveNotice() {
  if (!auth.patient) {
    emit("login");
    return;
  }
  const v = await api("/subscriptions", "POST", {
    patientId: auth.patient,
    departmentId: p.full.departmentId,
    doctorId: p.filters.doctorId || p.full.doctorId,
    from: p.filters.from,
    to: p.filters.to,
    period: p.filters.period || p.full.period,
  });
  note.value =
    "候补已登记：" + v.subscriptionId + "。不占号；有提醒后需重新查询。";
}
</script>
<template>
  <section class="panel">
    <div class="section-head">
      <span class="step">02</span>
      <div>
        <h2>选科与医生比较</h2>
        <p>也可以跳过辅助选科，直接按已知科室预约。</p>
      </div>
    </div>
    <SemanticPanel
      :lookup-pending="lookupPending"
      @choose="(id) => emit('aiChoose', id)"
      @manual="emit('aiManual')"
    />
    <details>
      <summary>用演示标签辅助选科</summary>
      <form class="fields" @submit.prevent="run(triage)">
        <label
          >标签或诉求<input
            required
            maxlength="500"
            v-model="text"
            placeholder="如：复诊、健康咨询、关节" /></label
        ><button :disabled="busy">查看匹配理由</button>
      </form>
      <div v-if="matches">
        <p v-if="!matches.items.length">{{ matches.fallback }}</p>
        <article class="sub" v-for="m in matches.items">
          <h3>{{ m.name }}</h3>
          <p>
            命中：{{ m.matched.join("、") }}。{{
              m.reasons.join("；")
            }}。接诊范围：{{ m.scope }}
          </p>
          <button class="ghost" @click="emit('department', m.departmentId)">
            使用这个科室
          </button>
        </article>
        <small v-if="matches.version"
          >已发布规则：{{ matches.version }}。仅作目录导航，不作诊断。</small
        >
      </div>
    </details>
    <details>
      <summary>同科医生并列比较</summary>
      <div class="fields">
        <label v-for="d in docs" class="check"
          ><input type="checkbox" :value="d.doctorId" v-model="compareIds" />{{
            d.name
          }}</label
        ><button
          :disabled="busy || compareIds.length < 2"
          @click="run(compare)"
        >
          比较所选医生
        </button>
      </div>
      <p v-if="docs.length < 2">当前科室不足两位医生，可直接选时段。</p>
      <div class="cards">
        <article v-for="d in comparison" class="sub">
          <b>{{ d.name }}</b>
          <p>{{ d.scope }}</p>
          <p>{{ d.campus || "待咨询" }} · {{ money(d.fee) }}</p>
          <p>最早可约：{{ d.earliest ? fmt(d.earliest) : d.note }}</p>
        </article>
      </div>
    </details>
    <div v-if="full" class="sub" id="alternatives">
      <h3>{{ full.doctorName }} · {{ fmt(full.startsAt) }} 已满</h3>
      <p>只放宽你勾选的条件。候补不会代你预约。</p>
      <div class="fields">
        <label
          class="check"
          v-for="v in [
            ['date', '同医换日'],
            ['period', '换上下午'],
            ['doctorId', '同科换医'],
          ]"
          ><input type="checkbox" v-model="changes" :value="v[0]" />{{
            v[1]
          }}</label
        ><button class="ghost" @click="run(alternatives)">查看备选</button
        ><button :disabled="busy" @click="run(reserveNotice)">
          候补这个时段
        </button>
      </div>
      <p v-if="alts && !alts.items.length">保持这些条件时没有可用备选。</p>
      <div class="cards" v-if="alts">
        <article class="card" v-for="a in alts.items">
          <b>{{ a.doctorName }} · {{ fmt(a.startsAt) }}</b>
          <p>{{ a.campusName }} · {{ money(a.fee) }}</p>
          <p>
            {{
              alts.reasons
                .find((x) => x.slotId === a.slotId)
                ?.changes.map((c) => c.reason)
                .join("、") || "符合原筛选"
            }}
          </p>
          <button @click="emit('select', a)">选择这个备选</button>
        </article>
      </div>
    </div>
    <p v-if="note" role="status" class="notice">{{ note }}</p>
  </section>
</template>
