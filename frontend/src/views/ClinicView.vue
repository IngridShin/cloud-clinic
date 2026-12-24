<script setup>
import { ref, reactive, onMounted, watch, computed, nextTick } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  api,
  query,
  operation,
  replay,
  finish,
  auth,
  isLoginNotice,
  loginNotice,
  needsRelogin,
  read,
  save,
  clear,
  money,
  day,
} from "../api/http";
import Explore from "./Explore.vue";
import SemanticPanel from "./SemanticPanel.vue";
import { displayDate, displayVisitTime } from "../clinic-display";
import PatientHeader from "./PatientHeader.vue";
import PatientHome from "./PatientHome.vue";
import AccountCenter from "./AccountCenter.vue";
import TransferDesk from "./TransferDesk.vue";
import OutpatientDesk from "./OutpatientDesk.vue";
import AdminView from "./AdminView.vue";
import HoldPanel from "./HoldPanel.vue";
import "../style-extra.css";
// 这里负责串起患者端的选科、查号、预约与记录页；授权与院内六岗界面分别交给子组件。
const full = ref(null);
const route = useRoute(),
  router = useRouter(),
  notice = ref(""),
  busy = ref(false),
  deps = ref([]),
  campuses = ref([]),
  docs = ref([]),
  slots = ref([]),
  records = ref([]),
  patients = ref([]),
  detail = ref(null),
  selected = ref(read("draft")),
  departmentSelect = ref(null),
  loginOpen = ref(false),
  semanticExpanded = ref(false),
  confirmCancel = ref(false);
const credentials = reactive({ account: "demo01", password: "" }),
  filters = reactive(
    read("filters") || {
      departmentId: "general",
      from: day(0),
      to: day(8),
      campusId: "",
      doctorId: "",
      period: "",
      feeMax: "",
    },
  );
const label = { ACTIVE: "有效", CANCELLED: "已取消", RESCHEDULED: "已改约" };
// 前端按角色显示入口是为了让操作简单，不是授权证据；每次写入仍由后端检查真实岗位。
const clinical = computed(() =>
  [
    "CASHIER",
    "DOCTOR",
    "EXAM",
    "LAB",
    "PROCEDURE",
    "PHARMACY",
    "ADMISSION",
  ].includes(auth.user?.role),
);
const desks = [
  ["cashier", "挂号收费"],
  ["doctor", "林医生接诊"],
  ["doctor2", "周医生接诊"],
  ["doctor3", "秦医生接诊"],
  ["exam", "检查"],
  ["lab", "检验"],
  ["procedure", "处置岗（门诊治疗）"],
  ["pharmacy", "药房"],
  ["admission", "东院区入院登记"],
  ["admission2", "西院区入院登记"],
];
function enterDesk(id) {
  credentials.account = id;
  credentials.password = "";
  loginOpen.value = true;
  nextTick(() =>
    document.querySelector('input[autocomplete="current-password"]')?.focus(),
  );
}
const nav = computed(() =>
  clinical.value
    ? [["outpatient", "院内工作台"]]
    : auth.user?.role === "STAFF"
      ? [
          ["", "公开查询"],
          ["admin", "配置台"],
        ]
      : [
          ["", "查号预约"],
          ["records", "我的预约"],
          ["account", "个人工作台"],
        ],
);
function tab() {
  return route.params.tab || "";
}
// 患者首页只是导航层：点选入口不会提交预约，也不会向模型发送任何就诊资料。
const patientMember = computed(() => auth.user?.role === "PATIENT");
const patientLanding = computed(() => patientMember.value && ["", "guide"].includes(tab()));
const showBooking = computed(() => !clinical.value && (patientMember.value ? tab() === "booking" : !tab()));
const patientSection = computed(() => tab() === "account" ? "people" : tab());
const operatorLabels = {
  CASHIER: "挂号收费", DOCTOR: "门诊接诊", EXAM: "检查执行", LAB: "检验执行",
  PROCEDURE: "门诊治疗岗", PHARMACY: "药房发药", ADMISSION: "入院登记", STAFF: "门诊配置",
};
const operatorTitle = computed(() => operatorLabels[auth.user?.role] || "");
const employeeView = computed(() => clinical.value || (auth.user?.role === "STAFF" && tab() === "admin"));
const pageTitle = computed(() => ({records:"预约记录",account:"个人工作台"}[tab()] || "门诊服务"));
const pageLead = computed(() => tab() === "records" ? "查看预约、报到指引和可办理的操作。" : tab() === "account" ? "管理就诊人、代办授权、消息和候补。" : "");
function focusStage(id) {
  return nextTick(() => {
    const el = document.getElementById(id);
    el?.focus({preventScroll:true});
    el?.scrollIntoView({block:"nearest"});
  });
}
function openLogin() {
  loginOpen.value = true;
  focusStage("login-account");
}
const sessionDialog = ref(null);
let signedInAccount = "";
function openRelogin() {
  // 本页曾成功登录才知道账号输入值；刷新后不能把旧会话 ID 当作用户名。
  credentials.account = signedInAccount;
  credentials.password = "";
  loginOpen.value = true;
  focusStage(signedInAccount ? "login-password" : "login-account");
}
function showLoginNotice() {
  const dialog = sessionDialog.value;
  if (!loginNotice.value || !dialog?.isConnected || dialog.open) return;
  // 若已展示明确的业务回执，先让用户读完，避免两个原生弹层互相盖住。
  const existing = document.querySelector("dialog[open]");
  if (existing) {
    existing.addEventListener("close", showLoginNotice, { once: true });
    return;
  }
  dialog.showModal();
}
function continueLogin() {
  const expired = loginNotice.value?.expired;
  sessionDialog.value?.close();
  if (expired) openRelogin();
  else openLogin();
}
watch([loginNotice, () => route.fullPath], showLoginNotice, { flush: "post" });
async function navigatePatient(to) {
  detail.value = null;
  confirmCancel.value = false;
  const target = to === "ai" ? { path: "/booking", query: { panel: "ai" } } :
    to === "people" ? { path: "/account", query: { panel: "people" } } : { path: "/" + to };
  await router.push(target);
  await nextTick();
  if (to === "ai") return revealSemantic();
  if (to === "people") {
    const d = document.getElementById("manage-people");
    if (d instanceof HTMLDetailsElement) {
      d.open = true;
      d.scrollIntoView({block: "start"});
      d.querySelector("summary")?.focus({preventScroll:true});
      return;
    }
  }
  window.scrollTo({top: 0, behavior: "instant"});
  document.querySelector("main h1")?.focus({preventScroll: true});
}
function go(t) {
  detail.value = null;
  confirmCancel.value = false;
  router.push("/" + t);
}
// 视觉层快捷入口：展开原有 AI 区块，不提交数据或改变当前科室。
function revealSemantic(toggle = false) {
  const panel = document.querySelector("[data-testid='ai-triage']");
  if (!(panel instanceof HTMLDetailsElement)) return;
  panel.open = toggle ? !panel.open : true;
  if (!panel.open) return;
  panel.scrollIntoView({block:"nearest"});
  panel.querySelector("input")?.focus({preventScroll:true});
}
function syncSemantic(e) {
  semanticExpanded.value = e.currentTarget.open;
  if (!semanticExpanded.value && document.activeElement === document.body)
    document.getElementById("booking-semantic-entry")?.focus({preventScroll:true});
}
const appointmentIdNode = ref(null), copyMessage = ref("");
watch(() => detail.value?.appointmentId, () => { copyMessage.value = ""; });

// 只复制这张卡的原始编号，不附带患者信息；复制本身不会触发预约或报到请求。
async function copyAppointmentId() {
  const node = appointmentIdNode.value;
  if (!node || !detail.value) return;
  const id = detail.value.appointmentId;
  copyMessage.value = "";
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(id);
      if (appointmentIdNode.value === node) copyMessage.value = "已复制预约编号";
      return;
    } catch {
      // 被浏览器拒绝时不显示成功，改为选中完整编号供手动复制。
    }
  }
  // 用户可能已切到另一张报到卡，旧请求不能选中新卡内容或覆盖新卡提示。
  if (appointmentIdNode.value !== node) return;
  const selection = window.getSelection();
  if (selection) {
    const range = document.createRange();
    range.selectNodeContents(node);
    selection.removeAllRanges();
    selection.addRange(range);
    copyMessage.value = "未能自动复制。编号已选中，请手动复制。";
  } else {
    copyMessage.value = "未能自动复制，请选中完整预约编号后手动复制。";
  }
}
async function inspectAppointment(id) {
  await opened(id);
  await focusStage("arrival-card-title");
}
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  notice.value = "";
  try {
    await fn();
  } catch (e) {
    if (!isLoginNotice(e)) notice.value = e.message || String(e);
  } finally {
    busy.value = false;
  }
}
async function list() {
  if (!filters.departmentId) {
    slots.value = [];
    return;
  }
  const r = await api("/slots" + query(filters));
  slots.value = r.items;
  save("filters", { ...filters });
}
async function doctors() {
  docs.value = (
    await api("/doctors" + query({ departmentId: filters.departmentId }))
  ).items;
}
async function favorites() {
  if (!auth.user || auth.user.role !== "PATIENT") return;
  patients.value = (await api("/patients")).items;
  if (!patients.value.some((x) => x.patientId === auth.patient)) {
    auth.patient = patients.value[0]?.patientId || "";
    save("patient", auth.patient);
  }
}
async function appointments() {
  if (!auth.patient) {
    records.value = [];
    return;
  }
  records.value = (
    await api("/appointments" + query({ patientId: auth.patient }))
  ).items;
}
async function opened(id) {
  detail.value = await api("/appointments/" + id);
  confirmCancel.value = false;
  await router.replace({ path: "/records", query: { id } });
}
async function init() {
  deps.value = (await api("/departments")).items;
  campuses.value = (await api("/campuses")).items;
  if (!deps.value.some((x) => x.departmentId === filters.departmentId))
    filters.departmentId = deps.value[0]?.departmentId || "";
  await doctors();
  await list();
  await favorites();
  await appointments();
  if (clinical.value && tab() !== "outpatient") go("outpatient");
  if (tab() === "records" && typeof route.query.id === "string" && auth.user)
    await opened(route.query.id);
}
// 若本次登录切换了账号，上一位的草稿和待核实操作都不能沿用。
async function login() {
  const data = await api("/sessions", "POST", credentials);
  if (auth.user?.accountId && auth.user.accountId !== data.accountId) {
    clear();
    finish();
    selected.value = null;
  }
  auth.user = data;
  save("auth", data);
  signedInAccount = credentials.account;
  credentials.password = "";
  loginOpen.value = false;
  auth.patient = "";
  await favorites();
  await appointments();
  if (clinical.value) {
    selected.value = null;
    save("draft", null);
    go("outpatient");
  } else if (data.role === "STAFF") go("admin");
  else if (data.role === "PATIENT" && !tab()) go(selected.value ? "booking" : "");
  notice.value = data.role === "PATIENT" && !selected.value ? "" : "已登录 " + data.name;
}
async function logout() {
  try {
    await api("/sessions", "DELETE");
  } catch (e) {
    if (e.status !== 401) throw e;
  }
  clear();
  auth.user = null;
  signedInAccount = "";
  auth.patient = "";
  auth.pending = null;
  records.value = [];
  detail.value = selected.value = null;
  patients.value = [];
  go("");
  notice.value = "已退出，草稿和操作键已清除。";
}
// 实际就诊人可能与当前账号不同。切换前先处理上笔业务，再清空筛选、草稿和旧记录。
async function changePatient() {
  if (auth.pending) throw new Error("请先核实上次操作");
  save("patient", auth.patient);
  selected.value = detail.value = full.value = null;
  save("draft", null);
  Object.assign(filters, {
    departmentId: deps.value[0]?.departmentId || "",
    doctorId: "",
    campusId: "",
    from: day(0),
    to: day(8),
    period: "",
    feeMax: "",
  });
  save("filters", null);
  if (tab() === "records") await router.replace("/records");
  await appointments();
  await doctors();
  await list();
}
// Reusing the filter flow must never select a slot or create an appointment.
// 确认 AI 建议仅改变查询科室。只有用户之后选定具体时段并点击确认，才进入 book。
async function chooseSemanticDepartment(id) {
  if (busy.value || !deps.value.some((d) => d.departmentId === id)) return;
  if (id === filters.departmentId) await run(list);
  else filters.departmentId = id; // existing watcher fetches doctors and slots
  notice.value = "已确认科室，可查看号源；尚未预约。";
  await nextTick();
  departmentSelect.value?.focus();
}
function select(s) {
  full.value = null;
  selected.value = s;
  save("draft", s);
  notice.value = "";
  if (!auth.user) openLogin();
  else focusStage("booking-review-title");
}
// 按钮提交的是就诊人和时段。operation 管理重试键，成功后根据服务器返回的预约号重新加载详情。
async function book() {
  const x = await operation("/appointments", {
    patientId: auth.patient,
    slotId: selected.value.slotId,
  });
  selected.value = null;
  save("draft", null);
  go("records");
  await appointments();
  await opened(x.appointmentId);
  await list();
  notice.value = "预约成功：" + x.appointmentId;
}
async function cancel() {
  const id = detail.value.appointmentId;
  await operation("/appointments/" + id + "/cancel", {});
  await opened(id);
  await appointments();
  await list();
  notice.value = "已取消，名额已归还。";
}
// 断网不代表预约失败：先查原操作键；找不到也不能擅自换新键再发，以免重复占号。
async function recover(retry = false) {
  const p = auth.pending;
  if (!p) return;
  let val;
  if (retry) val = await replay();
  else {
    let state;
    try {
      state = await api("/operations/" + p.key);
    } catch (e) {
      if (e.status === 404) {
        notice.value =
          "服务器暂未查到原键，不能据此判断失败；请稍后再查或用原键重试。";
        return;
      }
      throw e;
    }
    if (state.status === "PROCESSING") {
      notice.value = "仍在处理中，请稍后核实。";
      return;
    }
    finish();
    if (state.status === "FAILED") {
      notice.value =
        "操作已明确失败：" +
        (state.result?.message || state.errorCode) +
        "。请核对原预约或草稿后再试。";
      await list();
      await appointments();
      return;
    }
    val = state.result || state;
  }
  const id = val.newId || val.appointmentId || p.body?.appointmentId;
  if (p.path === "/appointments") {
    selected.value = null;
    save("draft", null);
  }
  if (id) {
    await router.push("/records");
    await opened(id);
  }
  await list();
  await appointments();
  notice.value =
    "操作已核实成功：" +
    (val.newId || val.holdId || val.appointmentId || id || "已记录");
}
async function showFull(s) {
  full.value = s;
  selected.value = null;
  save("draft", null);
  await nextTick();
  document
    .getElementById("alternatives")
    ?.scrollIntoView({ behavior: "smooth", block: "center" });
}
async function recordFromMessage(id) {
  go("records");
  await opened(id);
}
// 通知不是号源凭证。点开时重查实时余号，被别人先约走便继续走满号/候补流程。
async function slotFromMessage(id) {
  const s = await api("/slots/" + encodeURIComponent(id));
  go(patientMember.value ? "booking" : "");
  filters.departmentId = s.departmentId;
  filters.from = s.day;
  filters.to = s.day;
  filters.doctorId = s.doctorId;
  filters.period = s.period;
  filters.campusId = s.campusId;
  filters.feeMax = "";
  await list();
  notice.value = s.remaining
    ? "已重新查号，仍有余号；请核对后自行提交。"
    : "重查时已满，候补仍按原条件等待。";
  if (s.remaining) select(s);
  else await showFull(s);
}
watch(
  () => filters.departmentId,
  () => {
    filters.doctorId = "";
    run(async () => {
      await doctors();
      await list();
    });
  },
);
watch(
  () => route.params.tab,
  () => {
    if (tab() === "records") run(appointments);
    if (!showBooking.value) semanticExpanded.value = false;
  },
);
// 直接打开带标记的书签、刷新、浏览器前进/后退时，与点击首页入口行为一致。
// 这里仅恢复面板的显示状态；只有点击“匹配演示标签”才会发送文本。
watch(() => [route.fullPath, patientMember.value], async () => {
  if (patientMember.value && tab() === "booking" && route.query.panel === "ai") {
    await nextTick(); revealSemantic();
  }
}, { immediate: true, flush: "post" });
onMounted(() => run(init));
</script>
<template>
  <dialog ref="sessionDialog" class="session-dialog" role="alertdialog" aria-modal="true"
    aria-labelledby="session-dialog-title" aria-describedby="session-dialog-message" @close="loginNotice = null">
    <template v-if="loginNotice">
      <div class="session-dialog-heading">
        <span aria-hidden="true">!</span>
        <h2 id="session-dialog-title">{{ loginNotice.expired ? "登录已过期" : "需要登录" }}</h2>
      </div>
      <p id="session-dialog-message">{{ loginNotice.message }}</p>
      <div class="session-dialog-actions">
        <button type="button" class="ghost" @click="sessionDialog?.close()">稍后</button>
        <button type="button" class="session-dialog-primary" autofocus @click="continueLogin">{{ loginNotice.expired ? "重新登录" : "去登录" }}</button>
      </div>
    </template>
  </dialog>
  <PatientHeader v-if="patientMember" :active="patientSection" :name="auth.user?.name" :busy="busy"
    :needs-relogin="needsRelogin" @navigate="navigatePatient" @logout="run(logout)" @relogin="openRelogin" />
  <header v-else class="system-header" :class="{ 'operator-header': operatorTitle }">
    <div class="shell bar">
      <div class="brand">
        <span class="brandmark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none"><path d="M7 18h10.5a3.5 3.5 0 0 0 .5-7 5.6 5.6 0 0 0-10.8-1A4 4 0 0 0 7 18Z" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/><path d="M12 11v5m-2.5-2.5h5" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg></span>
        <div><strong>云脑诊疗</strong><small>{{ operatorTitle ? "院内工作台" : "门诊服务" }}</small></div>
      </div>
      <nav v-if="!clinical" :aria-label="operatorTitle ? '管理端导航' : '门诊服务导航'">
        <button v-for="n in nav" :key="n[0]" :class="{ active: tab() === n[0] }" :aria-current="tab() === n[0] ? 'page' : undefined" @click="go(n[0])">{{ n[1] }}</button>
      </nav>
      <div class="user">
        <details v-if="!auth.user && !loginOpen" class="desk-menu">
          <summary>院内岗位演示入口</summary>
          <div class="desk-popover">
            <strong>选择工作岗位</strong>
            <p>每次只以一个岗位登录；请使用本机演示口令。</p>
            <div class="desk-grid">
              <button v-for="[id, label] in desks" :key="id" class="ghost" @click="enterDesk(id)">{{ label }} · {{ id }}</button>
            </div>
          </div>
        </details>
        <button v-if="needsRelogin" type="button" class="ghost" @click="openRelogin">重新登录</button>
        <span v-else-if="auth.user" class="account-name"><b>{{ auth.user.name }}</b><small v-if="operatorTitle">{{ operatorTitle }}</small></span
        ><button
          v-if="auth.user"
          class="ghost"
          :disabled="busy"
          @click="run(logout)"
        >
          退出</button
        ><button v-else id="demo-login-entry" class="ghost" @click="openLogin">登录演示账号</button>
      </div>
    </div>
  </header>
  <main class="shell" :class="[clinical ? 'clinic-shell' : 'patient-shell', { 'portal-shell': patientLanding, 'booking-page': showBooking, 'employee-shell': employeeView }]">
    <h1 v-if="clinical" class="sr-only" tabindex="-1">{{ operatorTitle }}工作台</h1>
    <div v-if="!showBooking && !patientLanding && !employeeView" class="page-intro task-intro">
      <div>
        <h1 tabindex="-1">{{ pageTitle }}</h1>
        <p v-if="pageLead" class="lead">{{ pageLead }}</p>
      </div>
    </div>
    <div v-if="patientMember && !patientLanding && !showBooking" class="who patient-context">
      <label for="detail-patient">实际就诊人</label>
      <select id="detail-patient"
        v-model="auth.patient"
        :disabled="!!auth.pending"
        @change="run(changePatient)"
      >
        <option v-for="p in patients" :key="p.patientId" :value="p.patientId">
          {{ p.name }} · {{ p.self ? "本人" : "授权代办" }}
        </option>
      </select>
    </div>
    <p role="status" class="notice" v-if="notice">{{ notice }}</p>
    <section v-if="auth.pending && !busy" class="warn">
      <b>上一笔操作的结果需要核实</b>
      <p>请勿重新预约。可查询原键，或按原请求重试。</p>
      <button @click="run(() => recover())">核实原操作</button>
      <button class="ghost" @click="run(() => recover(true))">原键重试</button>
    </section>
    <section v-if="loginOpen" class="panel login-workspace" aria-labelledby="login-title">
      <div class="login-copy">
        <h2 id="login-title">登录演示账号</h2>
        <p>患者本人 <b>demo01</b>，代办人 <b>demo02</b>，管理员 <b>staff</b>。口令由项目运行者在本机配置。</p>
        <p class="login-mode">实训演示，不发生真实交易。</p>
      </div>
      <form class="fields" @submit.prevent="run(login)">
        <label for="login-account">账号<input id="login-account" v-model="credentials.account" required autocomplete="username" /></label>
        <label for="login-password">口令<input id="login-password" v-model="credentials.password" type="password" autocomplete="current-password" required /></label>
        <div class="form-actions">
          <button :disabled="busy">登录</button>
          <button type="button" class="ghost" @click="loginOpen = false; focusStage('demo-login-entry')">返回</button>
        </div>
      </form>
    </section>
    <PatientHome v-if="patientLanding" :guide="tab() === 'guide'" @navigate="navigatePatient" />
    <TransferDesk
      v-if="auth.user?.role === 'ADMISSION' && tab() === 'outpatient'"
      registrar
      :key="auth.user.accountId"
    />
    <OutpatientDesk
      v-else-if="clinical && tab() === 'outpatient'"
      :key="auth.user.accountId"
    />
    <div v-if="showBooking" class="patient-bento booking-room">
    <section class="panel slot-panel booking-block" aria-labelledby="slot-lookup-title">
      <div class="booking-section-head">
        <div>
          <h1 id="slot-lookup-title" tabindex="-1">门诊预约</h1>
          <p class="lead">选择科室、院区与日期，查看可预约时段。</p>
        </div>
        <div v-if="patientMember" class="booking-person">
          <label for="booking-patient">实际就诊人</label>
          <select id="booking-patient" v-model="auth.patient" :disabled="!!auth.pending" @change="run(changePatient)">
            <option v-for="p in patients" :key="p.patientId" :value="p.patientId">{{ p.name }} · {{ p.self ? "本人" : "授权代办" }}</option>
          </select>
        </div>
      </div>
      <form class="fields slot-filters" @submit.prevent="run(list)">
        <div class="booking-department">
          <div class="booking-field-head">
            <label for="booking-department">科室</label>
            <button type="button" class="booking-ai-entry" id="booking-semantic-entry" aria-controls="booking-semantic"
              :aria-expanded="semanticExpanded" @click="revealSemantic(true)">不确定挂哪科？<span class="sr-only"> AI 辅助选科</span></button>
          </div>
          <select id="booking-department" aria-label="科室" ref="departmentSelect" v-model="filters.departmentId">
            <option v-for="d in deps" :key="d.departmentId" :value="d.departmentId">{{ d.name }}</option>
          </select>
        </div>
        <label for="booking-campus">院区<select id="booking-campus" v-model="filters.campusId">
          <option value="">全部院区</option>
          <option v-for="c in campuses" :key="c.campusId" :value="c.campusId">{{ c.name }}</option>
        </select></label>
        <label class="booking-date" for="booking-from">
          起始日期<span class="native-date">
            <input id="booking-from" type="date" lang="zh-CN" v-model="filters.from" required />
            <span v-if="displayDate(filters.from)" class="native-date-display" aria-hidden="true">{{ displayDate(filters.from, true) }}</span>
          </span>
        </label>
        <label class="booking-date" for="booking-to">
          结束日期<span class="native-date">
            <input id="booking-to" type="date" lang="zh-CN" v-model="filters.to" required />
            <span v-if="displayDate(filters.to)" class="native-date-display" aria-hidden="true">{{ displayDate(filters.to, true) }}</span>
          </span>
        </label>
        <details class="extra-filters">
          <summary>更多筛选 <small>医生、时段、费用</small></summary>
          <div class="extra-fields">
            <label>医生<select v-model="filters.doctorId"><option value="">全部医生</option><option v-for="d in docs" :value="d.doctorId">{{ d.name }}</option></select></label>
            <label>时段<select v-model="filters.period"><option value="">全天</option><option value="AM">上午</option><option value="PM">下午</option></select></label>
            <label>费用上限（分）<input type="number" v-model="filters.feeMax" min="0" placeholder="不限" /></label>
          </div>
        </details>
        <button :disabled="busy">查找号源</button>
      </form>
      <SemanticPanel id="booking-semantic" class="booking-semantic"
        :lookup-pending="busy" @toggle="syncSemantic" @choose="chooseSemanticDepartment"
        @manual="departmentSelect?.focus()"
      />
      <div class="slot-results">
      <div class="slot-heading">
        <h2>可查时段 <span class="result-count">{{ slots.length }}</span></h2>
        <p>北京时间 · 余号实时变动</p>
      </div>
      <div v-if="slots.length" class="slot-col-head" aria-hidden="true"><span>出诊医生</span><span>院区</span><span>就诊时间</span><span>余号</span><span>挂号费 / 操作</span></div>
      <div class="cards slot-cards">
        <article v-for="s in slots" :key="s.slotId" class="card slot-card" :class="{ 'slot-full': !s.remaining }">
          <div class="slot-card-top">
            <div class="slot-provider"><h3>{{ s.doctorName }}</h3><div class="meta">{{ s.departmentName }}</div></div>
          </div>
          <div class="slot-visit">
            <span class="slot-campus"><span class="sr-only">就诊院区：</span>{{ s.campusName }}</span>
            <div class="slot-time"><time :datetime="s.startsAt">{{ displayVisitTime(s.startsAt) }}</time></div>
          </div>
          <b class="slot-status" :class="{ 'slot-status-full': !s.remaining }">{{ s.remaining ? "剩余 " + s.remaining + " 个" : "已满" }}</b>
          <div class="slot-card-foot"><strong>{{ money(s.fee) }}</strong>
          <button
            v-if="s.remaining"
            :disabled="busy || !!auth.pending"
            @click="select(s)"
          >
            选择时段</button
          ><button v-else class="ghost" @click="showFull(s)">备选与候补</button>
          </div>
        </article>
        <p v-if="!slots.length" class="slot-empty">这些条件下暂无可显示的排班。</p>
      </div>
      </div>
    </section>
    <aside class="booking-support-strip" aria-label="预约辅助">
    <Explore
      :filters="filters"
      :deps="deps"
      :docs="docs"
      :slots="slots"
      :full="full"
      @department="
        (v) => {
          filters.departmentId = v;
          notice = '已选科室，返回上方查看相应号源。';
        }
      "
      @select="select"
      @login="openLogin"
    />
    <article v-if="auth.user?.role !== 'STAFF'" class="tile my-record-card">
      <button class="ghost rail-link" @click="go('records')">查看我的预约 <span aria-hidden="true">→</span></button>
    </article>
    </aside>
    </div>
    <section v-if="showBooking && selected" class="panel booking-review" aria-labelledby="booking-review-title">
      <div class="flow-head"><div><h2 id="booking-review-title" tabindex="-1">预约前核对</h2>
        <p>确认下列信息后，再提交这笔预约。</p></div></div>
      <dl class="visit-facts">
        <div><dt>实际就诊人</dt><dd>{{ patients.find((x) => x.patientId === auth.patient)?.name || "请先登录" }}</dd></div>
        <div><dt>院区</dt><dd>{{ selected.campusName }}</dd></div>
        <div><dt>医生 / 科室</dt><dd>{{ selected.doctorName }} · {{ selected.departmentName }}</dd></div>
        <div><dt>就诊时间（北京时间）</dt><dd><time :datetime="selected.startsAt">{{ displayVisitTime(selected.startsAt) }}</time></dd></div>
        <div><dt>挂号费</dt><dd>{{ money(selected.fee) }}</dd></div>
      </dl>
      <p class="arrival-guide"><strong>报到指引</strong> {{ selected.guide }}</p>
      <p class="cutoff-line">退号截止：{{ displayVisitTime(selected.cancelCutoff) }}；改约截止：{{ displayVisitTime(selected.rescheduleCutoff) }}</p>
      <div class="form-actions">
        <button :disabled="busy || !auth.patient || !!auth.pending" @click="run(book)">确认预约</button>
        <button class="ghost" @click="selected = null; save('draft', null); focusStage('slot-lookup-title')">返回筛选</button>
      </div>
    </section>
    <div v-if="!clinical && tab() === 'records'" class="records-workspace">
      <section class="panel records-list" aria-labelledby="records-list-title">
        <div class="flow-head"><div><h2 id="records-list-title">预约列表</h2><p>按当前实际就诊人查看。</p></div></div>
        <p v-if="!records.length" class="empty-state">{{ auth.user ? "当前就诊人暂无预约。" : "请先登录，再查看预约记录。" }}</p>
        <div v-for="a in records" :key="a.appointmentId" class="record-row" :class="{'is-selected': detail?.appointmentId === a.appointmentId}">
          <span><b class="record-id">{{ a.appointmentId }}</b><small>{{ label[a.status] || a.status }}</small></span>
          <button class="ghost" :aria-current="detail?.appointmentId === a.appointmentId ? 'true' : undefined"
            @click="run(() => inspectAppointment(a.appointmentId))">查看报到卡</button>
        </div>
      </section>
      <section v-if="detail" class="panel record-card" aria-labelledby="arrival-card-title">
        <div class="flow-head"><div><h2 id="arrival-card-title" tabindex="-1">报到卡</h2><p>到院时核对预约编号与实际就诊人。</p></div>
          <span class="record-state" :class="{'is-active':detail.status === 'ACTIVE'}">{{ label[detail.status] || detail.status }}</span>
        </div>
        <dl class="visit-facts">
          <div><dt>院区</dt><dd>{{ detail.slot.campusName }}</dd></div>
          <div><dt>出诊医生</dt><dd>{{ detail.slot.doctorName }}</dd></div>
          <div><dt>就诊时间（北京时间）</dt><dd><time :datetime="detail.slot.startsAt">{{ displayVisitTime(detail.slot.startsAt) }}</time></dd></div>
          <div><dt>就诊人编号</dt><dd class="op-code">{{ detail.patientId }}</dd></div>
          <div class="appointment-reference">
            <dt>预约编号</dt>
            <dd>
              <div class="reference-actions">
                <span :key="detail.appointmentId" ref="appointmentIdNode" class="op-code">{{ detail.appointmentId }}</span>
                <button type="button" class="ghost" @click="copyAppointmentId">复制预约编号</button>
              </div>
              <span class="copy-message" role="status">{{ copyMessage }}</span>
            </dd>
          </div>
        </dl>
        <p class="arrival-guide"><strong>报到指引</strong> {{ detail.guide }}</p>
        <p v-if="detail.checkedIn" class="notice">已到院登记，不再开放线上退号或改约。</p>
        <p class="cutoff-line">退号截止：{{ displayVisitTime(detail.cancelCutoff) }}；改约截止：{{ displayVisitTime(detail.rescheduleCutoff) }}</p>
        <div v-if="detail.status === 'ACTIVE' && !detail.checkedIn" class="record-actions">
          <button v-if="!confirmCancel" class="danger" @click="confirmCancel = true">退号</button>
          <div v-if="confirmCancel" class="warn cancel-confirm">
            <p>退号会释放当前名额，不能撤销。</p>
            <div class="form-actions">
              <button :disabled="busy || !!auth.pending" @click="run(cancel)">确认退号</button>
              <button class="ghost" @click="confirmCancel = false">保留预约</button>
            </div>
          </div>
          <HoldPanel :key="detail.appointmentId" :detail="detail" :deps="deps"
            @changed="(id) => run(async () => { await opened(id); await appointments(); await list(); })"
          />
        </div>
      </section>
      <section v-else-if="records.length" class="panel record-idle" aria-label="报到卡">
        <h2>报到卡</h2><p>从预约列表选一条记录，查看就诊地点和办理选项。</p>
      </section>
    </div>
    <AccountCenter
      v-if="!clinical && tab() === 'account'"
      :show-people="route.query.panel === 'people'"
      @favorites="run(favorites)"
      @record="(id) => run(() => recordFromMessage(id))"
      @slot="(id) => run(() => slotFromMessage(id))"
    /><AdminView
      v-if="auth.user?.role === 'STAFF' && tab() === 'admin'"
      :campuses="campuses"
    />
  </main>
</template>

<style scoped>
.session-dialog { position:fixed; inset:0; margin:auto; width:min(420px,calc(100% - 32px)); max-height:calc(100dvh - 32px); overflow:auto; padding:24px; border:1px solid var(--line); border-radius:6px; color:var(--text); background:#fff; box-shadow:0 12px 48px rgb(31 35 41 / 18%); }
.session-dialog::backdrop { background:rgb(31 35 41 / 38%); }
.session-dialog-heading { display:flex; align-items:center; gap:12px; }
.session-dialog-heading > span { display:grid; place-items:center; flex:0 0 32px; height:32px; border-radius:50%; background:var(--primary-tint); color:var(--primary); font-size:20px; font-weight:700; }
#app .session-dialog h2 { margin:0; font-size:20px; }
#app .session-dialog p { margin:12px 0 0; font-size:14px; overflow-wrap:anywhere; }
.session-dialog-actions { display:flex; justify-content:flex-end; gap:8px; flex-wrap:wrap; margin-top:24px; }
#app .session-dialog .session-dialog-primary { color:#fff; background:var(--primary); border-color:var(--primary); }
#app .session-dialog .session-dialog-primary:hover { color:#fff; background:var(--text); border-color:var(--text); }
.op-code { overflow-wrap: anywhere; }
.appointment-reference { grid-column: span 2; min-width: 0; }
.reference-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.reference-actions .op-code { min-width: 0; max-width: 100%; user-select: all; }
.copy-message { display: block; color: var(--muted); font-size: 12px; font-weight: 400; }
</style>
