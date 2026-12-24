<script setup>
import { ref, computed, nextTick, onMounted } from "vue";
import "../clinical-workspace-v11.css";
import TransferDesk from "./TransferDesk.vue";
import ClinicalReport from "./ClinicalReport.vue";
import { api, auth, money, fmt, isLoginNotice } from "../api/http";
// 六岗共用一套界面：收费岗围绕预约/就诊工作，医生处理本人的就诊，执行岗处理本岗单据。
const role = auth.user.role;
const roles = {
  CASHIER: "挂号收费",
  DOCTOR: "门诊接诊",
  EXAM: "检查执行",
  LAB: "检验执行",
  PROCEDURE: "门诊治疗",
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
  error = ref(false),
  feedbackTarget = ref("queue");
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
async function run(fn, target = "queue") {
  if (busy.value) return;
  feedbackTarget.value = target;
  busy.value = true;
  error.value = false;
  banner.value = "";
  try {
    await fn();
  } catch (e) {
    if (isLoginNotice(e)) return;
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
// 以下仅包含界面文案和焦点管理；业务状态、权限筛选及写入请求仍由上面的既有方法负责。
const display = {
  CASHIER: {queue:"登记与收费队列", subject:"就诊", task:"选择就诊核对收费", step:"先用报到卡核对并登记，再按登记时的挂号费办理模拟收费。"},
  DOCTOR: {queue:"接诊队列", subject:"就诊", task:"选择就诊查看记录", step:"从本医生的已收费就诊中选择记录，再填写门诊记录、签发单据或查看回传结果。"},
  EXAM: {queue:"检查单队列", subject:"单据", task:"选择检查单", step:"核对就诊人与检查单，录入并回传本次检查结果。"},
  LAB: {queue:"检验单队列", subject:"单据", task:"选择检验单", step:"核对就诊人后，按单据逐项录入检验值、单位及结果。"},
  PROCEDURE: {queue:"处置单队列", subject:"单据", task:"选择处置单", step:"核对就诊人和处置单，执行换药、注射等治疗处置医嘱，并登记结果。"},
  PHARMACY: {queue:"待办与已发处方", subject:"处方", task:"选择处方核对发药", step:"先核对就诊人，再对照签发明细复核药品、规格和数量。"},
}[role];
const detailRegion = ref(null), queueRegion = ref(null);
const mobileDetail = ref(false);
let queueScroll = 0;
const showingDetail = computed(() => mobileDetail.value && Boolean(visit.value || chosen.value));
const narrow = () => window.matchMedia("(max-width: 760px)").matches;

function currentRow(row) {
  return row.orderId ? chosen.value?.orderId === row.orderId : visit.value?.visitId === row.visitId;
}
async function showDetails() {
  mobileDetail.value = true;
  await nextTick();
  if (narrow()) {
    detailRegion.value?.focus({ preventScroll: true });
    detailRegion.value?.scrollIntoView({ behavior: "instant", block: "start" });
  }
}
async function pickAndShow(row) {
  if (narrow()) queueScroll = window.scrollY;
  // 手机从队列重开同一条记录时继续手头的输入；切换记录时仍走原有读取。
  if (!(narrow() && currentRow(row))) await pick(row);
  await showDetails();
}
async function returnToQueue() {
  mobileDetail.value = false;
  await nextTick();
  const selected = queueRegion.value?.querySelector(".queue-selected button");
  const target = selected || queueRegion.value;
  window.scrollTo({ top: queueScroll, behavior: "instant" });
  const box = selected?.getBoundingClientRect();
  const topBar = document.querySelector("#app > header")?.getBoundingClientRect().bottom ?? 0;
  // 新登记或刷新后队列可能变短，原滚动位置不能保证仍能看到当前项。
  if (!selected || box.top < Math.max(topBar, 0) || box.bottom > window.innerHeight) {
    target?.scrollIntoView({ behavior: "instant", block: selected ? "center" : "start" });
  }
  target?.focus({ preventScroll: true });
}
async function registerAndShow() {
  if (narrow()) queueScroll = window.scrollY;
  await register();
  feedbackTarget.value = "charge";
  await showDetails();
}
function jumpTo(id) {
  const target = detailRegion.value?.querySelector("#" + id);
  target?.focus({ preventScroll: true });
  target?.scrollIntoView({ behavior: "instant", block: "start" });
}
function feedbackFor(target) {
  return banner.value && feedbackTarget.value === target;
}
onMounted(() => run(queue));
</script>
<template>
  <section class="panel outpatient cw-workspace cw-layout-v12" :class="{'doctor-bento': role === 'DOCTOR', 'cw-mobile-detail-open': showingDetail}">
    <header class="cw-title">
      <div><h2>{{ roles[role] }}工作台</h2><p>{{ display.step }}</p></div>
      <span class="cw-context">院内业务</span>
    </header>
    <form
      v-if="role === 'CASHIER'"
      class="sub fields cw-registration" aria-labelledby="cw-new-registration"
      @submit.prevent="run(previewRegistration, 'registration')"
    >
      <h3 id="cw-new-registration">预约报到登记</h3>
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
        <button type="button" :disabled="busy" @click="run(registerAndShow, 'registration')">
          核对并登记
        </button>
      </div>
      <p v-if="feedbackFor('registration')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
    </form>
    <!-- 使用一个读屏提示源；对应操作旁的可见副本不重复播报。 -->
    <p v-if="banner" class="sr-only" role="status">
      {{ banner }}
    </p>
    <div class="op-split">
      <aside class="op-rail">
        <section class="queue-side cw-queue" ref="queueRegion" tabindex="-1" aria-labelledby="cw-queue-label">
          <div class="cw-section-head"><h3 id="cw-queue-label">{{ display.queue }}</h3>
            <span v-if="queueLoaded" class="cw-count" aria-label="当前队列条数">{{ items.length }} 条</span>
          </div>
          <p class="cw-caption">最近 80 条，可按完整编号查历史。</p>
    <form
      class="fields op-query"
      @submit.prevent="
        run(async () => {
          await queue();
          visit = null;
          chosen = null;
          mobileDetail = false;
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
        <p v-if="feedbackFor('queue')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
        <p v-if="!queueLoaded && busy" class="cw-empty-state" role="status">正在读取本岗队列…</p>
        <p v-if="queueLoaded && !items.length" class="cw-empty-state">暂无匹配记录。可清空查询条件后重新查询。</p>
        <article
          v-for="x in items"
          :key="x.orderId || x.visitId"
          class="op-tile"
          :class="{ 'queue-selected': x.orderId ? chosen?.orderId === x.orderId : visit?.visitId === x.visitId }"
        >
          <div class="cw-row-main">
            <strong>{{ x.title || x.patientName }}</strong>
            <span class="op-state" :class="{'cw-finished':x.state==='CLOSED' || x.state==='DONE'}">{{ stateName(x) }}</span>
          </div>
          <small><template v-if="x.orderId">{{ types[x.kind] }} · {{ x.orderId }}<br /></template>就诊号 {{ x.visitId }}</small>
          <button
            type="button"
            class="ghost"
            :disabled="busy"
            :aria-current="currentRow(x) ? 'true' : undefined" aria-controls="cw-detail"
            @click="run(() => pickAndShow(x))"
          >
            {{ role === "CASHIER" ? "查看收费详情" : isExecutor ? "查看单据" : "打开就诊" }}
          </button>
        </article>
      </section>
      </aside>
      <section class="clinic-detail-side" ref="detailRegion" tabindex="-1" id="cw-detail" aria-label="当前记录详情">
        <button v-if="visit || chosen" class="ghost cw-back" type="button" :disabled="busy" @click="returnToQueue"><span aria-hidden="true">← </span>返回工作队列</button>
        <div v-if="visit" class="sub op-detail">
          <header class="cw-detail-title cw-visit-heading">
            <div>
              <span class="cw-kicker">门诊就诊记录</span>
              <h3>{{ visit.patientName }} <small>{{ visit.patientId }}</small></h3>
              <p>就诊号 <b data-testid="visit-id">{{ visit.visitId }}</b></p>
            </div>
            <span class="op-state">{{ states[visit.state] }}</span>
          </header>
          <dl v-if="role === 'CASHIER'" class="cw-facts cw-visit-references">
            <div><dt>接诊医生</dt><dd>{{ visit.doctorName }}</dd></div>
            <div><dt>预约号</dt><dd>{{ visit.appointmentId }}</dd></div>
          </dl>
          <div v-if="role === 'CASHIER'" class="cw-charge" aria-label="登记与收费">
            <div><b>{{ money(visit.receiptId ? visit.amountCents : visit.feeCents) }}</b>
              <span>{{ visit.receiptId ? "已模拟收费" : "尚未模拟收费" }}</span></div>
            <p v-if="visit.receiptId">凭据 {{ visit.receiptId }} · {{ visit.chargedBy }} · {{ fmt(visit.paidAt) }}</p>
            <p>登记 {{ visit.cashierId }} · {{ fmt(visit.registeredAt) }}</p>
          </div>
          <button
            v-if="role === 'CASHIER' && !visit.receiptId"
            :disabled="busy"
            @click="run(markPaid, 'charge')"
          >
            确认模拟挂号收费
          </button>
          <p v-if="feedbackFor('charge')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
          <template v-if="role === 'DOCTOR'">
            <nav class="cw-record-jumps" aria-label="门诊记录页内导航">
              <button type="button" @click="jumpTo('cw-record-chart')">门诊记录</button>
              <button type="button" @click="jumpTo('cw-record-orders')">单据与结果</button>
              <button type="button" @click="jumpTo('cw-record-transfer')">转住院</button>
            </nav>
            <details class="cw-visit-meta">
              <summary>预约与收费凭据</summary>
              <dl class="cw-facts cw-visit-references">
                <div><dt>接诊医生</dt><dd>{{ visit.doctorName }}</dd></div>
                <div><dt>预约号</dt><dd>{{ visit.appointmentId }}</dd></div>
              </dl>
              <div class="cw-charge" aria-label="登记与收费">
                <div><b>{{ money(visit.receiptId ? visit.amountCents : visit.feeCents) }}</b>
                  <span>{{ visit.receiptId ? "已模拟收费" : "尚未模拟收费" }}</span></div>
                <p v-if="visit.receiptId">凭据 {{ visit.receiptId }} · {{ visit.chargedBy }} · {{ fmt(visit.paidAt) }}</p>
                <p>登记 {{ visit.cashierId }} · {{ fmt(visit.registeredAt) }}</p>
              </div>
            </details>
            <section id="cw-record-chart" class="cw-record-section" tabindex="-1" aria-labelledby="cw-chart-title">
            <h3 id="cw-chart-title">门诊记录</h3>
            <form class="main-chart cw-chart" v-if="!visit.closedAt" @submit.prevent="run(saveChart, 'chart')">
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
            <p v-if="feedbackFor('chart')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
            </section>
            <section id="cw-record-orders" class="cw-record-section" tabindex="-1" aria-labelledby="cw-orders-title">
            <h3 id="cw-orders-title">本次就诊的单据与结果</h3>
            <form
              v-if="visit.chart && !visit.closedAt"
              class="sub cw-orderform"
              @submit.prevent="run(issue, 'orders')"
            >
              <h3>签发本次单据</h3>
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
              <button class="ghost" :disabled="busy">签发单据</button>
            </form>
            <p v-if="feedbackFor('orders')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
            <p v-if="!visit.orders?.length" class="cw-empty-state">尚未开单；无需执行未开立的分支。</p>
            <article class="op-tile cw-order-row" v-for="o in visit.orders" :key="o.orderId">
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
                @click="run(() => review(o), 'review-' + o.orderId)"
              >
                标记结果已阅
              </button>
              <p v-if="feedbackFor('review-' + o.orderId)" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
            </article>
            </section>
            <section id="cw-record-transfer" class="cw-record-section" tabindex="-1" aria-label="转住院与办理状态">
              <TransferDesk :key="visit.visitId" :visit="visit" />
            </section>
            <button
              v-if="visit.chart && !visit.closedAt"
              class="ghost"
              :disabled="busy"
              @click="run(closeVisit, 'close')"
            >
              结束本次就诊
            </button>
            <p v-if="feedbackFor('close')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
          </template>
        </div>
        <div v-else-if="chosen" class="sub op-detail">
          <header class="cw-detail-title"><div><span class="cw-kicker">{{ types[chosen.kind] }}</span><h3>{{ chosen.title }}</h3></div>
            <span class="op-state">{{ stateName(chosen) }}</span></header>
          <dl class="cw-facts">
            <div><dt>就诊人编号</dt><dd>{{ chosen.patientId }}</dd></div>
            <div><dt>就诊号</dt><dd>{{ chosen.visitId }}</dd></div>
            <div class="cw-wide"><dt>单据编号</dt><dd>{{ chosen.orderId }}</dd></div>
          </dl>
          <p v-if="chosen.signedItem" class="cw-reference">
            签发明细：{{ chosen.signedItem.drug }} /
            {{ chosen.signedItem.spec }} × {{ chosen.signedItem.quantity }}
          </p>
          <form v-if="!chosen.doneAt" class="cw-exec-form" @submit.prevent="run(fulfill, 'execution')">
            <h3>{{ role==="PHARMACY" ? "发药复核" : "执行与回写" }}</h3>
            <label :class="{ 'cw-lab-patient': role === 'LAB' }"
              >复核就诊人编号<input required v-model="checkPid" maxlength="48"
            /></label>
            <template v-if="role === 'LAB'">
              <div v-for="m in chosen.metrics" :key="m.code" class="cw-lab-metric-row">
                <label>{{ m.label }}数值
                  <input required v-model="metricInputs[m.code].value" inputmode="decimal" />
                </label>
                <label>{{ m.label }}单位
                  <input required v-model="metricInputs[m.code].unit" :placeholder="m.unit" />
                </label>
              </div>
            </template>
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
          <p v-if="feedbackFor('execution')" class="cw-feedback" :class="{ 'cw-feedback-error': error }" aria-hidden="true">{{ banner }}</p>
        </div>
        <div v-else class="cw-placeholder">
          <span class="cw-kicker">当前{{ display.subject }}</span>
          <h3>{{ display.task }}</h3><p>从工作队列打开一条记录，在这里核对资料并继续办理。</p>
        </div>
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
/* 检验岗先核对身份：各指标另起一行，左填数值、右填该指标的单位。 */
.cw-lab-metric-row {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: inherit;
  align-items: end;
}
.cw-lab-metric-row > label {
  min-width: 0;
}
@media (max-width: 440px) {
  .cw-lab-patient {
    grid-column: 1 / -1;
  }
  .cw-lab-metric-row {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
