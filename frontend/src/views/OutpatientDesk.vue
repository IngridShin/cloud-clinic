<script setup>
import { ref, computed, onMounted } from "vue";
import TransferDesk from "./TransferDesk.vue";
import ClinicalReport from "./ClinicalReport.vue";
import { api, auth, money, fmt } from "../api/http";
// 六岗共用一套界面：收费岗围绕预约/就诊工作，医生处理本人的就诊，执行岗处理本岗单据。
const role = auth.user.role;
const roles = {
  CASHIER: "挂号收费",
  DOCTOR: "门诊接诊",
  EXAM: "检查执行",
  LAB: "检验执行",
  PROCEDURE: "处置执行",
  PHARMACY: "药房发药",
};
const types = {
  EXAM: "检查单",
  LAB: "检验单",
  PROCEDURE: "处置单",
  RX: "处方",
};
const states = {
  REGISTERED: "已登记 · 待模拟收费",
  WAITING: "已收费 · 待接诊",
  IN_VISIT: "接诊中",
  CLOSED: "已结束",
  PENDING: "待执行",
  DONE: "已完成",
};
function stateName(row) {
  return row.kind === "RX"
    ? row.state === "DONE"
      ? "已发药"
      : "已签发"
    : states[row.state];
}
const isExecutor = !["CASHIER", "DOCTOR"].includes(role);
// visit 是整趟门诊；chosen 是执行岗选中的一张单。不能拿就诊号当单号提交结果。
const q = ref(""),
  items = ref([]),
  visit = ref(null),
  chosen = ref(null),
  aid = ref(""),
  pid = ref(""),
  chart = ref(""),
  kind = ref("EXAM"),
  title = ref(""),
  result = ref(""),
  busy = ref(false),
  banner = ref(""),
  error = ref(false);
const drug = ref(""),
  spec = ref(""),
  quantity = ref(""),
  checkPid = ref(""),
  actualDrug = ref(""),
  actualSpec = ref(""),
  actualQty = ref(""),
  metricInputs = ref({});
const queueLoaded = ref(false);
const registrationPreview = ref(null);
const samePreview = computed(
  () =>
    registrationPreview.value &&
    registrationPreview.value.appointmentId === aid.value.trim() &&
    registrationPreview.value.patientId === pid.value.trim(),
);
async function previewRegistration() {
  registrationPreview.value = null;
  registrationPreview.value = await api(
    base + "/registrations/preview",
    "POST",
    { appointmentId: aid.value.trim(), patientId: pid.value.trim() },
  );
  banner.value = "请核对院区、医生、时段与挂号费后确认登记。";
}
let intent = null;
const base = "/outpatient",
  visitUrl = () => base + "/visits/" + encodeURIComponent(visit.value.visitId);
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  error.value = false;
  banner.value = "";
  try {
    await fn();
  } catch (e) {
    error.value = true;
    banner.value = e.message || String(e);
  } finally {
    busy.value = false;
  }
}
// 队列由服务端按当前账号筛选；页面不会先下载全部患者数据再自行隐藏。
async function queue() {
  queueLoaded.value = false;
  items.value = [];
  items.value = (
    await api(base + "/queue?q=" + encodeURIComponent(q.value.trim()))
  ).items;
  queueLoaded.value = true;
}
function setVisit(v) {
  visit.value = v;
  chart.value = v.chart || "";
  chosen.value = null;
}
async function pick(row) {
  if (isExecutor) {
    chosen.value = row;
    checkPid.value = "";
    actualDrug.value = "";
    actualSpec.value = "";
    actualQty.value = "";
    metricInputs.value = Object.fromEntries(
      (row.metrics || []).map((m) => [m.code, { value: "", unit: "" }]),
    );
    result.value = row.result || "";
    return;
  }
  setVisit(await api(base + "/visits/" + encodeURIComponent(row.visitId)));
  title.value = "";
  intent = null;
}
async function reload() {
  await queue();
  if (visit.value) setVisit(await api(visitUrl()));
  if (chosen.value) {
    chosen.value =
      items.value.find((x) => x.orderId === chosen.value.orderId) || null;
    result.value = chosen.value?.result || "";
  }
}
// 预约编号和实际就诊人编号都要核对；成功后用返回的 visitId 串起后续操作，不再办理第二次预约。
async function register() {
  if (!samePreview.value) return;
  setVisit(
    await api(base + "/registrations", "POST", {
      appointmentId: aid.value.trim(),
      patientId: pid.value.trim(),
      expectedFeeCents: registrationPreview.value.feeCents,
    }),
  );
  registrationPreview.value = null;
  q.value = visit.value.visitId;
  await queue();
  banner.value = "登记已核实 · " + visit.value.visitId;
}
async function markPaid() {
  setVisit(await api(visitUrl() + "/charge", "POST", {}));
  await queue();
  banner.value = "模拟收费已记录，不发生真实交易。";
}
async function saveChart() {
  setVisit(await api(visitUrl() + "/chart", "PUT", { chart: chart.value }));
  await queue();
  banner.value = "门诊记录已保存。";
}
// 同一次开单在网络重试时沿用 intentKey；用户改了就诊、项目或标题，才视为新的一次开单。
async function issue() {
  const key = JSON.stringify([
    visit.value.visitId,
    kind.value,
    title.value.trim(),
    ...(kind.value === "RX"
      ? [drug.value.trim(), spec.value.trim(), quantity.value]
      : []),
  ]);
  if (!intent || intent.form !== key)
    intent = { form: key, id: crypto.randomUUID() };
  setVisit(
    await api(visitUrl() + "/orders", "POST", {
      kind: kind.value,
      title: title.value.trim(),
      intentKey: intent.id,
      ...(kind.value === "RX"
        ? {
            drug: drug.value.trim(),
            spec: spec.value.trim(),
            quantity: quantity.value,
          }
        : {}),
    }),
  );
  title.value = "";
  drug.value = "";
  spec.value = "";
  quantity.value = "";
  intent = null;
  banner.value = "单据已签发，可由对应岗位执行。";
}
// 文本说明之外，检验值和实发明细分别以结构化字段提交；后端重新核对单据、人员和签发明细。
async function fulfill() {
  const o = await api(
    base +
      "/orders/" +
      encodeURIComponent(chosen.value.orderId) +
      "/fulfillment",
    "PUT",
    {
      result: result.value.trim(),
      visitId: chosen.value.visitId,
      patientId: checkPid.value.trim(),
      ...(role === "LAB"
        ? {
            metrics: (chosen.value.metrics || []).map((m) => ({
              code: m.code,
              ...metricInputs.value[m.code],
            })),
          }
        : {}),
      ...(role === "PHARMACY"
        ? {
            drug: actualDrug.value.trim(),
            spec: actualSpec.value.trim(),
            quantity: actualQty.value,
          }
        : {}),
    },
  );
  chosen.value = o;
  await queue();
  banner.value = "执行结果已回写原就诊。";
}
// 医生的“已阅”和执行岗的“已完成”独立保存。检查报告已经回传但医生没读，仍不能结诊。
async function review(o) {
  setVisit(
    await api(
      visitUrl() + "/orders/" + encodeURIComponent(o.orderId) + "/review",
      "POST",
      {},
    ),
  );
  banner.value = "结果已阅。";
}
async function closeVisit() {
  setVisit(await api(visitUrl() + "/close", "POST", {}));
  await queue();
  banner.value = "本次就诊已结束，记录保留供查询。";
}
const hint = computed(() =>
  role === "CASHIER"
    ? "核对报到卡的预约编号和实际就诊人编号。教学演练允许对未过期的未来样例提前报到，登记后再模拟收费。"
    : role === "DOCTOR"
      ? "仅显示排给本医生且完成模拟收费的就诊。接诊后按需开单，无需经过所有分支。"
      : "只显示本岗位的单据。核对同一就诊与单据编号后提交执行结果。",
);
onMounted(() => run(queue));
</script>
<template>
  <section class="panel outpatient">
    <div class="section-head">
      <span class="step">院</span>
      <div>
        <h2>{{ roles[role] }}工作台</h2>
        <p>{{ hint }}</p>
      </div>
    </div>
    <p class="op-tip">
      课程模拟 · 只填虚构文字，本系统不提供医疗建议或真实收费。
    </p>
    <form
      v-if="role === 'CASHIER'"
      class="sub fields"
      @submit.prevent="run(previewRegistration)"
    >
      <label
        >预约编号<input
          v-model="aid"
          required
          maxlength="48"
          placeholder="见患者报到卡 a-…"
      /></label>
      <label
        >就诊人编号<input
          v-model="pid"
          required
          maxlength="48"
          placeholder="如 p01"
      /></label>
      <button :disabled="busy">核对预约信息</button>
      <div v-if="samePreview" class="sub" data-testid="registration-preview">
        <b
          >{{ registrationPreview.campus }} ·
          {{ registrationPreview.doctor }}</b
        >
        <p>
          {{ fmt(registrationPreview.startsAt) }} 至
          {{ fmt(registrationPreview.endsAt) }}（北京时间） · 挂号费
          {{ money(registrationPreview.feeCents) }}
        </p>
        <button type="button" :disabled="busy" @click="run(register)">
          核对并登记
        </button>
      </div>
    </form>
    <form
      class="fields op-query"
      @submit.prevent="
        run(async () => {
          await queue();
          visit = null;
          chosen = null;
        })
      "
    >
      <label
        >按编号查询<input
          v-model="q"
          maxlength="80"
          :placeholder="
            isExecutor || role === 'DOCTOR'
              ? '完整就诊号、预约号或本岗单号'
              : '完整就诊号或预约号'
          "
      /></label>
      <button class="ghost" :disabled="busy">查询工作队列</button>
      <button type="button" class="ghost" :disabled="busy" @click="run(reload)">
        刷新当前状态
      </button>
    </form>
    <p v-if="banner" :class="error ? 'warn' : 'notice'" role="status">
      {{ banner }}
    </p>
    <div class="op-split">
      <section>
        <h3>工作队列</h3>
        <p class="meta">默认显示近期 80 条，可按完整编号查历史。</p>
        <p v-if="queueLoaded && !items.length">暂无匹配记录。</p>
        <article
          v-for="x in items"
          :key="x.orderId || x.visitId"
          class="op-tile"
        >
          <div class="op-state">
            {{ stateName(x) }}<span v-if="x.kind"> · {{ types[x.kind] }}</span>
          </div>
          <strong>{{ x.title || x.patientName }}</strong
          ><small>{{ x.visitId }}</small>
          <button
            type="button"
            class="ghost"
            :disabled="busy"
            @click="run(() => pick(x))"
          >
            {{ isExecutor ? "查看单据" : "打开就诊" }}
          </button>
        </article>
      </section>
      <section>
        <div v-if="visit" class="sub op-detail">
          <span class="op-state">{{ states[visit.state] }}</span>
          <h3>门诊就诊记录</h3>
          <p>
            就诊编号：<b data-testid="visit-id">{{ visit.visitId }}</b
            ><br />预约编号：{{ visit.appointmentId }}<br />就诊人：{{
              visit.patientName
            }}（{{ visit.patientId }}） · {{ visit.doctorName }}
          </p>
          <p>
            登记：{{ visit.cashierId }} · {{ fmt(visit.registeredAt)
            }}<br /><template v-if="visit.receiptId"
              >模拟收费：{{ money(visit.amountCents) }} ·
              {{ visit.chargedBy }} · {{ fmt(visit.paidAt) }}<br />凭据：{{
                visit.receiptId
              }}</template
            ><template v-else
              >尚未模拟收费，应收 {{ money(visit.feeCents) }}</template
            >
          </p>
          <button
            v-if="role === 'CASHIER' && !visit.receiptId"
            :disabled="busy"
            @click="run(markPaid)"
          >
            确认模拟挂号收费
          </button>
          <template v-if="role === 'DOCTOR'">
            <form v-if="!visit.closedAt" @submit.prevent="run(saveChart)">
              <label
                >虚构门诊记录<textarea
                  v-model="chart"
                  maxlength="1000"
                  required
                  rows="3"
                  placeholder="示例：虚构就诊人已报到，记录本次演示经过。"
                ></textarea></label
              ><button :disabled="busy">保存接诊记录</button>
            </form>
            <p v-else>
              <b>门诊记录</b>：{{ visit.chart }}<br />结束：{{
                visit.closedBy
              }}
              · {{ fmt(visit.closedAt) }}
            </p>
            <form
              v-if="visit.chart && !visit.closedAt"
              class="sub"
              @submit.prevent="run(issue)"
            >
              <label
                >单据类型<select v-model="kind">
                  <option v-for="(label, k) in types" :value="k">
                    {{ label }}
                  </option>
                </select></label
              >
              <label
                >虚构项目名称<input
                  v-model="title"
                  required
                  maxlength="120"
                  placeholder="如：演示检查甲"
              /></label>
              <template v-if="kind === 'RX'"
                ><label
                  >签发药品名称<input
                    v-model="drug"
                    maxlength="80"
                    required
                    placeholder="模拟药品甲" /></label
                ><label
                  >签发规格<input
                    v-model="spec"
                    maxlength="60"
                    required
                    placeholder="教学包装S" /></label
                ><label
                  >签发数量<input
                    v-model="quantity"
                    type="number"
                    min="1"
                    max="999"
                    step="1"
                    required /></label
              ></template>
              <button :disabled="busy">签发单据</button>
            </form>
            <TransferDesk :key="visit.visitId" :visit="visit" />
            <h3>本次就诊的单据与结果</h3>
            <p v-if="!visit.orders?.length">尚未开单；无需执行未开立的分支。</p>
            <article class="op-tile" v-for="o in visit.orders" :key="o.orderId">
              <strong>{{ types[o.kind] }} · {{ o.title }}</strong
              ><small>{{ o.orderId }}</small>
              <p>
                {{ stateName(o) }} · 签发 {{ o.issuedBy }}，{{
                  fmt(o.issuedAt)
                }}
              </p>
              <p v-if="o.doneAt">
                {{ o.result }}<br />执行 {{ o.doneBy }}，{{ fmt(o.doneAt) }}
              </p>
              <div v-if="o.metrics && o.doneAt">
                <span v-for="m in o.metrics" :key="m.code"
                  >{{ m.label }}：{{ m.value }} {{ m.unit }}　</span
                >
              </div>
              <p v-if="o.signedItem">
                签发：{{ o.signedItem.drug }} / {{ o.signedItem.spec }} ×
                {{ o.signedItem.quantity }}
              </p>
              <p v-if="o.dispensedItem">
                实际发药：{{ o.dispensedItem.drug }} /
                {{ o.dispensedItem.spec }} × {{ o.dispensedItem.quantity }}
              </p>
              <p v-if="o.reviewedAt">
                已阅结果 · {{ o.reviewedBy }} · {{ fmt(o.reviewedAt) }}
              </p>
              <button
                v-if="
                  !visit.closedAt &&
                  ['EXAM', 'LAB'].includes(o.kind) &&
                  o.doneAt &&
                  !o.reviewedAt
                "
                class="ghost"
                :disabled="busy"
                @click="run(() => review(o))"
              >
                标记结果已阅
              </button>
            </article>
            <button
              v-if="visit.chart && !visit.closedAt"
              class="ghost"
              :disabled="busy"
              @click="run(closeVisit)"
            >
              结束本次就诊
            </button>
          </template>
        </div>
        <div v-else-if="chosen" class="sub op-detail">
          <span class="op-state">{{ stateName(chosen) }}</span>
          <h3>{{ types[chosen.kind] }} · {{ chosen.title }}</h3>
          <p>
            就诊编号：{{ chosen.visitId }}<br />单据编号：{{ chosen.orderId
            }}<br />就诊人：{{ chosen.patientId }}
          </p>
          <p v-if="chosen.signedItem">
            签发明细：{{ chosen.signedItem.drug }} /
            {{ chosen.signedItem.spec }} × {{ chosen.signedItem.quantity }}
          </p>
          <form v-if="!chosen.doneAt" @submit.prevent="run(fulfill)">
            <label
              >复核就诊人编号<input required v-model="checkPid" maxlength="48"
            /></label>
            <template v-if="role === 'LAB'"
              ><div v-for="m in chosen.metrics" :key="m.code">
                <label
                  >{{ m.label }}数值<input
                    required
                    v-model="metricInputs[m.code].value"
                    inputmode="decimal" /></label
                ><label
                  >{{ m.label }}单位<input
                    required
                    v-model="metricInputs[m.code].unit"
                    :placeholder="m.unit"
                /></label></div
            ></template>
            <template v-if="role === 'PHARMACY'"
              ><label
                >核验药品名称<input
                  required
                  v-model="actualDrug"
                  maxlength="80" /></label
              ><label
                >核验规格<input
                  required
                  v-model="actualSpec"
                  maxlength="60" /></label
              ><label
                >核验数量<input
                  required
                  v-model="actualQty"
                  type="number"
                  min="1"
                  max="999"
                  step="1" /></label
            ></template>
            <label
              >虚构执行结果<textarea
                v-model="result"
                required
                rows="3"
                maxlength="600"
                placeholder="示例：演示项目已完成，记录编号 X1。"
              ></textarea>
            </label>
            <button :disabled="busy">
              {{
                role === "PHARMACY"
                  ? "登记模拟发药"
                  : role === "PROCEDURE"
                    ? "登记处置执行"
                    : "提交回传结果"
              }}
            </button>
          </form>
          <p v-else>
            {{ chosen.result }}<br /><template
              v-for="m in chosen.metrics || []"
              :key="m.code"
              >{{ m.label }}：{{ m.value }} {{ m.unit }}<br /></template
            ><template v-if="chosen.dispensedItem"
              >实发：{{ chosen.dispensedItem.drug }} /
              {{ chosen.dispensedItem.spec }} ×
              {{ chosen.dispensedItem.quantity }}<br /></template
            >已由 {{ chosen.doneBy }} 于 {{ fmt(chosen.doneAt) }} 登记。
          </p>
        </div>
        <p v-else class="sub">
          从工作队列打开一条记录，查看详情和本岗位可执行的操作。
        </p>
      </section>
    </div>
    <ClinicalReport v-if="role === 'CASHIER'" />
  </section>
</template>
<style scoped>
.op-tip {
  border-left: 3px solid #8eae7a;
  padding-left: 0.8rem;
  color: #456452;
}
.op-query {
  margin: 1.3rem 0;
}
.op-split {
  display: grid;
  grid-template-columns: minmax(200px, 0.85fr) minmax(310px, 1.8fr);
  gap: 18px;
}
.op-tile {
  border: 1px solid #c5d8ce;
  border-radius: 12px;
  padding: 12px;
  margin: 10px 0;
  background: #fafdfb;
  overflow-wrap: anywhere;
}
.op-tile strong,
.op-tile small {
  display: block;
}
.op-tile small {
  color: #58675e;
}
.op-state {
  font-weight: 700;
  color: #16604d;
}
.op-detail {
  overflow-wrap: anywhere;
  margin-top: 0;
}
.op-detail textarea,
.op-detail input,
.op-detail select {
  width: 100%;
  margin-bottom: 8px;
}
.op-detail textarea {
  border: 1px solid #aabdb5;
  border-radius: 8px;
  padding: 8px;
  font: inherit;
}
.op-detail h3 {
  margin-top: 14px;
}
.op-detail .sub {
  margin: 12px 0;
}
.op-detail form > label {
  display: block;
}
.op-detail button,
.op-tile button {
  margin: 5px 0;
}
.op-split > section {
  min-width: 0;
}
@media (max-width: 720px) {
  .op-split {
    grid-template-columns: 1fr;
  }
  .op-query {
    display: grid;
  }
}
</style>
