<script setup>
import { showFeedback, showOperationError } from "../feedback";
import { openNativeDialog, releaseNativeDialog } from "../native-dialog";
import { ref, reactive, onMounted, watch, computed, nextTick, onBeforeUnmount } from "vue";
import { useRouter } from "vue-router";
import ClinicalReport from "./ClinicalReport.vue";
import { api, auth, day, isLoginNotice } from "../api/http";
const p = defineProps(["campuses"]);
const router = useRouter();
const cat = ref({ departments: [], doctors: [], schedules: [] }),
  rules = ref([]),
  busy = ref(false),
  ready = ref(false),
  pending = ref(null),
  scheduleIssue = ref(null);
const scheduleDialog = ref(null), scheduleResult = ref(null);
const editorPane = ref(null), issueAction = ref(null);

// 原生模态框位于浏览器顶层：即使从长表单底部提交，回执也在当前视口中央。
// 不定时关闭；Esc 或按钮都可以关闭。关闭回执不会重新发起写入。
async function showScheduleResult(result) {
  scheduleResult.value = result;
  await nextTick();
  openNativeDialog(scheduleDialog.value, 1);
}
onBeforeUnmount(() => releaseNativeDialog(scheduleDialog.value));
async function afterResultClose() {
  scheduleResult.value = null;
  await nextTick();
  // 成功后原“确认保存”按钮已移除；失败则保留原快照和专用恢复入口。
  (issueAction.value || editorPane.value?.querySelector(".admin-preview"))?.focus();
}
function acknowledgeResult() {
  scheduleDialog.value?.close();
  if (scheduleIssue.value) run(backFromScheduleIssue);
}
const dep = reactive({
  id: "general",
  campusId: "east",
  name: "",
  scope: "",
  limits: "",
  guide: "",
  status: "ACTIVE",
});
const dr = reactive({ id: "", departmentId: "general", name: "", scope: "" });
const rule = reactive({
  departmentId: "general",
  tags: "",
  reason: "",
  ruleId: "",
});
const sc = reactive({
  doctorId: "d1",
  campusId: "east",
  date: day(5),
  start: "09:00",
  end: "09:30",
  cancel: "08:00",
  reschedule: "08:00",
  capacity: 3,
  fee: 1500,
  override: "",
});
const change = reactive({
  key: "",
  mode: "capacity",
  value: "",
  capacity: 3,
  status: "OPEN",
  cut: "",
});
const escTime = (day, time) => day + "T" + time + ":00+08:00";
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  try {
    await fn();
  } catch (e) {
    showOperationError(e);
  } finally {
    busy.value = false;
  }
}
async function reload() {
  cat.value = await api("/admin/catalog");
  rules.value = (await api("/admin/rules")).items;
}
function fillDep(x) {
  Object.assign(dep, {
    id: x.departmentId,
    campusId: x.campusId || "east",
    name: x.name,
    scope: x.scope || "",
    limits: x.limits || "",
    guide: x.guide || "",
    status: x.status,
  });
}
// 预览保存请求的副本而不是表单引用，避免用户后来修改字段，导致“确认”的内容与看到的摘要不同。
function preview(path, method, body, summary) {
  // 未取得明确信息时先走“核对排班”，不能用另一份预览覆盖原请求。
  if (scheduleIssue.value || (busy.value && pending.value?.path.startsWith("/admin/schedules"))) return;
  pending.value = {
    path,
    method,
    body: structuredClone(JSON.parse(JSON.stringify(body))),
    summary,
  };
}
// 发布回执带新时段编号；调整回执必须属于本次提交的排班。残缺回包按“待核实”处理。
function hasScheduleReceipt(request, receipt, publishing) {
  if (typeof receipt?.scheduleId !== "string" || !receipt.scheduleId.trim() ||
      !Number.isInteger(receipt.version) || receipt.version < 1) return false;
  if (!publishing) return receipt.scheduleId === request.path.split("/").at(-1);
  return Array.isArray(receipt.slotIds) && receipt.slotIds.length === request.body.slots.length &&
    receipt.slotIds.every(id => typeof id === "string" && id.trim());
}
async function commit() {
  const p = pending.value;
  if (!p || scheduleIssue.value) return;
  const publishing = p.path === "/admin/schedules";
  const scheduling = publishing || p.path.startsWith("/admin/schedules/");
  const subject = scheduling ? reviewSubject.value : "";
  try {
    const receipt = await api(p.path, p.method, p.body);
    if (scheduling && !hasScheduleReceipt(p, receipt, publishing)) throw new Error("排班回执不完整。");
  } catch (e) {
    if (!scheduling || isLoginNotice(e)) throw e;
    // 已收到业务拒绝与没有收到可靠回执必须区分：后者可能已落库，不能提示重新发布。
    const rejected = e.status >= 400 && e.status < 500 && e.status !== 408;
    const help = {
      SCHEDULE_OVERLAP: "若要增加同一时段的号源，请改选另一位医生；同一医生不能重复排班，即使在不同院区。",
      CAPACITY_OCCUPIED: "这里填写总容量，不是剩余号数。已有预约或有效暂锁占用的号源不能删减。",
      VERSION_CONFLICT: "请重新读取排班，在最新版本上修改。",
    };
    scheduleIssue.value = {
      title: rejected ? "未保存" : "结果待核实",
      detail: rejected ? [e.message, help[e.code]].filter(Boolean).join(" ")
        : publishing
          ? "未取得可靠的发布回执。请先到「公开查询」按科室、院区、日期和医生查号，核对时段，不要重复提交。"
          : "未取得可靠的保存回执。请先重新读取这条排班，核对当前容量、状态或版本，不要重复提交。",
    };
    await showScheduleResult({ ...scheduleIssue.value, subject, success: false });
    return;
  }
  pending.value = null;
  const saved = "变更已保存并记录操作人。";
  if (scheduling) {
    const slot = publishing ? p.body.slots[0] : null;
    await showScheduleResult({
      success: true, title: publishing ? "发布成功" : "排班调整已保存",
      subject, time: slot ? slot.startsAt.slice(11,16) + "–" + slot.endsAt.slice(11,16) : "",
      detail: publishing ? "如需在同一时段增加号源，可改选其他医生后再预览。" : "新的排班设置已生效。",
    });
  }
  try {
    await reload();
    if (!scheduling) showFeedback(saved, "success");
  } catch (e) {
    if (isLoginNotice(e)) return; // 保留成功回执；会话弹窗会在回执关闭后显示。
    // 写入已成功：单独报告目录刷新失败，不撤销成功回执，也不提示用户再次提交。
    const warning = "目录未能刷新，请重新载入页面核对，不要重复提交。";
    if (scheduling && scheduleResult.value?.success) scheduleResult.value.warning = warning;
    else showFeedback(scheduling ? warning : saved + " " + warning, "warning");
  }
}
async function backFromScheduleIssue() {
  const unknown = scheduleIssue.value?.title === "结果待核实";
  const newSchedule = pending.value?.path === "/admin/schedules";
  scheduleIssue.value = null;
  pending.value = null;
  if (unknown && newSchedule) {
    await router.push("/");
    return;
  }
  if (unknown) currentSection.value = "adjust";
  await reload();
  showFeedback(unknown ? "已重新读取，请核对这条排班的当前值。" : "原表单已保留。修改后请重新预览。");
}
function createSchedule() {
  const f = sc;
  preview(
    "/admin/schedules",
    "POST",
    {
      doctorId: f.doctorId,
      campusId: f.campusId,
      date: f.date,
      cancelCutoff: escTime(f.date, f.cancel),
      rescheduleCutoff: escTime(f.date, f.reschedule),
      guideOverride: f.override || null,
      slots: [
        {
          startsAt: escTime(f.date, f.start),
          endsAt: escTime(f.date, f.end),
          capacity: Number(f.capacity),
          fee: Number(f.fee),
        },
      ],
    },
    "发布 " + f.date + " " + f.start + "–" + f.end + " 的新排班",
  );
}
// 改排班带上当前版本。服务端发现别人已先保存会拒绝，并要求刷新后重核。
function editSchedule() {
  const x = cat.value.schedules.find((x) => x.slotId === change.key);
  if (!x) throw new Error("请选择排班时段。");
  let body = { version: x.version };
  if (change.mode === "capacity")
    Object.assign(body, {
      slotId: x.slotId,
      capacity: Number(change.capacity),
    });
  if (change.mode === "status") body.status = change.status;
  if (change.mode === "guide") body.guideOverride = change.value || null;
  if (change.mode === "cut") {
    if (!change.cut) throw new Error("请填写新的截止时刻。");
    body.cancelCutoff = body.rescheduleCutoff = change.cut + ":00+08:00";
  }
  preview(
    "/admin/schedules/" + x.scheduleId,
    "PATCH",
    body,
    "调整排班 " + x.scheduleId,
  );
}
async function bootstrap() {
  if (auth.user?.role !== "STAFF") return;
  await run(async () => {
    await reload();
    const first = cat.value.departments[0];
    if (first) fillDep(first);
    ready.value = true;
  });
}
// 这些状态只切换配置台的阅读视图；不会触发后台变更。预览和提交仍使用上方原有快照流程。
const currentSection = ref("dept");
const sections = [
  { id: "dept", label: "科室与院区", hint: "科室状态与默认报到指引" },
  { id: "doctor", label: "医生资料", hint: "所属科室与接诊范围" },
  { id: "rule", label: "导诊规则", hint: "规则草稿、版本与发布" },
  { id: "publish", label: "发布排班", hint: "新增门诊时段" },
  { id: "adjust", label: "调整排班", hint: "已发布时段的号源与限制" },
  { id: "report", label: "核对与审计", hint: "挂号费核对与岗位操作记录" }
];
const current = computed(() => sections.find(x => x.id === currentSection.value));
const reviewRegion = ref(null), reportRegion = ref(null);
const campusLabel = id => (p.campuses || []).find(c => c.campusId === id)?.name || id || "未指定";
const doctorLabel = id => cat.value.doctors.find(d => d.doctorId === id)?.name || id;
// 这些都是已加载目录的只读提示。可编辑字段与写入请求仍由原来的表单提交处理。
const departmentLabel = id => cat.value.departments.find(d => d.departmentId === id)?.name || id;
const deptReference = computed(() => cat.value.departments.find(x => x.departmentId === dep.id));
const selectedSchedule = computed(() => cat.value.schedules.find(x => x.slotId === change.key));
// 日历字段仍然提交 YYYY-MM-DD；只为读数增加中文星期，避免原生控件受设备地区格式影响。
const dateReader = new Intl.DateTimeFormat("zh-CN", { year:"numeric", month:"long", day:"numeric", weekday:"short", timeZone:"UTC" });
function displayDay(s) {
  const raw = String(s || "").slice(0,10);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(raw)) return raw;
  const value = new Date(raw + "T00:00:00Z");
  return Number.isNaN(+value) ? raw : dateReader.format(value);
}
const displayStatus = s => ({ACTIVE:"启用", INACTIVE:"停用", DRAFT:"草稿", PUBLISHED:"已发布", ARCHIVED:"已归档", OPEN:"开放新约", CLOSED:"停止新约"})[s] || s;
const objectLabel = path => path.includes("/departments/") ? "科室资料" : path.includes("/doctors/") ? "医生资料" : path.includes("/rules/") ? "发布规则" : path.endsWith("/rules") ? "规则草稿" : path === "/admin/schedules" ? "新排班" : "排班调整";
const fieldNames = {id:"编号", name:"名称", campusId:"院区", departmentId:"科室编号", doctorId:"医生", scope:"接诊范围", limits:"接诊限制", guide:"报到指引", guideOverride:"覆盖指引", status:"状态", version:"核对版本", ruleId:"规则编号", tags:"导诊标签", reason:"匹配理由", date:"排班日期", cancelCutoff:"退号截止", rescheduleCutoff:"改约截止", slotId:"时段编号", capacity:"号源容量", startsAt:"开始时间", endsAt:"结束时间", fee:"挂号费"};
// 展示层从冻结的 pending.body 读数据，模板不会拿可继续编辑的表单冒充待写入内容。
function pretty(k, v) {
  if (v == null || v === "") return k === "guideOverride" ? "继承院区科室默认指引" : "未填写";
  if (k === "campusId") return campusLabel(v);
  if (k === "doctorId") return doctorLabel(v);
  if (k === "status") return displayStatus(v);
  if (k === "date") return displayDay(v);
  if (k === "fee") return "¥" + (Number(v) / 100).toFixed(2);
  if (Array.isArray(v)) return v.join("、");
  if (["cancelCutoff","rescheduleCutoff","startsAt","endsAt"].includes(k)) return String(v).replace("T", " ").replace(":00+08:00", "") + "（北京时间）";
  return String(v);
}
const reviewRows = computed(() => {
  if (!pending.value) return [];
  return Object.entries(pending.value.body).flatMap(([k,v]) => k === "slots"
    ? v.flatMap((slot,i) => Object.entries(slot).map(([a,b]) => [k+i+a, "时段 " + (i+1) + " · " + (fieldNames[a] || a), pretty(a,b)]))
    : [[k, fieldNames[k] || k, pretty(k,v)]]);
});
const reviewSubject = computed(() => {
  const snapshot = pending.value;
  if (!snapshot) return "";
  const { path, body } = snapshot;
  if (path.includes("/departments/")) return [body.name, campusLabel(body.campusId)].filter(Boolean).join(" · ");
  if (path.includes("/doctors/")) return [body.name, departmentLabel(body.departmentId)].filter(Boolean).join(" · ");
  if (path.endsWith("/publish")) return [path.split("/").at(-2), "版本 v" + body.version].join(" · ");
  if (path.endsWith("/rules")) return departmentLabel(body.departmentId);
  if (path === "/admin/schedules") return [doctorLabel(body.doctorId), campusLabel(body.campusId), displayDay(body.date)].filter(Boolean).join(" · ");
  const id = path.split("/").at(-1);
  const row = cat.value.schedules.find(x => x.scheduleId === id && (!body.slotId || x.slotId === body.slotId));
  return row ? [doctorLabel(row.doctorId), campusLabel(row.campusId), displayDay(row.day), id].filter(Boolean).join(" · ") : id;
});
watch(pending, async v => { if (v) { await nextTick(); reviewRegion.value?.focus(); } });
watch(currentSection, async id => {
  if (id === "report") { await nextTick(); const d = reportRegion.value?.querySelector("details"); if (d) d.open = true; }
});
onMounted(bootstrap);
</script>
<template>
  <section class="admin-console" :data-panel="currentSection" aria-labelledby="admin-title">
    <div class="admin-titlebar">
      <div>
        <h1 id="admin-title">门诊配置台</h1>
        <p>维护接诊资料、排班和导诊规则。</p>
      </div>
    </div>
    <p v-if="auth.user?.role !== 'STAFF'" class="admin-state" role="status">
      请使用工作人员演示账号登录。
    </p>
    <div v-else class="admin-work">
      <aside class="admin-index" aria-label="配置台工作目录">
        <div class="admin-index-desktop">
          <h2>工作目录</h2>
          <template v-for="(item, i) in sections" :key="item.id">
            <span v-if="i === 0 || i === 3 || i === 5" class="admin-group">
              {{ i === 0 ? "基础配置" : i === 3 ? "号源管理" : "运营核对" }}
            </span>
            <button
              type="button"
              :aria-pressed="currentSection === item.id"
              :class="{ chosen: currentSection === item.id }"
              @click="currentSection = item.id"
            >
              {{ item.label }}<span aria-hidden="true">›</span>
            </button>
          </template>
        </div>
        <label class="admin-index-mobile">
          工作目录
          <select v-model="currentSection" aria-label="工作目录">
            <option v-for="item in sections" :key="item.id" :value="item.id">{{ item.label }}</option>
          </select>
        </label>
      </aside>

      <div class="admin-content">
        <dialog ref="scheduleDialog" class="admin-result" aria-labelledby="admin-result-title"
          aria-describedby="admin-result-subject admin-result-detail" @close="afterResultClose">
          <template v-if="scheduleResult">
            <div class="admin-result-heading">
              <span class="admin-result-mark" aria-hidden="true">{{ scheduleResult.success ? "✓" : "!" }}</span>
              <h2 id="admin-result-title">{{ scheduleResult.title }}</h2>
            </div>
            <p id="admin-result-subject">{{ scheduleResult.subject }} <span v-if="scheduleResult.time" class="admin-result-time">{{ scheduleResult.time }}</span></p>
            <p id="admin-result-detail">{{ scheduleResult.detail }}</p>
            <p v-if="scheduleResult.warning" class="admin-result-warning" role="status">{{ scheduleResult.warning }}</p>
            <div class="admin-actions">
              <button type="button" class="admin-primary" autofocus @click="acknowledgeResult">
                {{ scheduleResult.success ? "知道了" : scheduleIssue?.title === "结果待核实" ? "前往核对排班" : "返回修改" }}
              </button>
            </div>
          </template>
        </dialog>
        <section
          v-if="pending"
          ref="reviewRegion"
          class="admin-review"
          aria-labelledby="admin-review-title"
          tabindex="-1"
        >
          <div class="admin-review-title">
            <div>
              <p class="admin-overline">复核并确认</p>
              <h2 id="admin-review-title">核对{{ objectLabel(pending.path) }}</h2>
            </div>
            <span class="admin-status">{{ scheduleIssue?.title || "待确认" }}</span>
          </div>
          <p v-if="scheduleIssue && !scheduleResult" role="alert" class="admin-state"><strong>{{ scheduleIssue.title }}：</strong>{{ scheduleIssue.detail }}</p>
          <p v-if="!scheduleIssue" class="sr-only">请核对预览，确认后才会写入。</p>
          <p v-if="reviewSubject" class="admin-review-subject">{{ reviewSubject }}</p>
          <p v-if="pending.path.includes('/rules/') && pending.path.endsWith('/publish')">{{ pending.summary }}</p>
          <dl class="admin-definition">
            <div v-for="row in reviewRows" :key="row[0]"><dt>{{ row[1] }}</dt><dd>{{ row[2] }}</dd></div>
          </dl>
          <details class="admin-payload">
            <summary>查看提交字段</summary><pre>{{ JSON.stringify(pending.body, null, 2) }}</pre>
          </details>
          <div class="admin-actions">
            <button v-if="scheduleIssue" ref="issueAction" class="ghost" :disabled="busy" @click="run(backFromScheduleIssue)">
              {{ scheduleIssue.title === "结果待核实" ? "前往核对排班" : "返回修改" }}
            </button>
            <template v-else>
              <button class="ghost" :disabled="busy" @click="pending = null; showFeedback('已放弃本次预览，未保存。')">放弃修改</button>
              <button class="admin-primary" :disabled="busy" @click="run(commit)">确认保存变更</button>
            </template>
          </div>
        </section>

        <div v-if="currentSection !== 'report' && !ready" class="admin-state" role="status">
          <p>{{ busy ? "正在读取当前配置…" : "配置资料尚未载入。" }}</p>
          <button v-if="!busy" class="ghost" @click="bootstrap">重新读取</button>
        </div>
        <div
          v-else-if="currentSection !== 'report'"
          :id="'admin-pane-' + currentSection"
          ref="editorPane" class="admin-card"
          :class="{ 'review-active': !!pending }"
        >
          <div class="admin-card-title"><h2>{{ current.label }}</h2><span>{{ current.hint }}</span></div>

          <section v-if="currentSection === 'dept'" class="admin-task">
            <div class="admin-object">
              <div class="admin-object-head">
                <div>
                  <h3>选择科室与院区</h3>
                  <p class="admin-caption">选择已有配置带入表单，也可填写新科室编号。</p>
                </div>
                <div class="admin-current">
                  <span>正在编辑</span>
                  <strong>{{ dep.name || dep.id || "未填写科室" }} <span aria-hidden="true">·</span> {{ campusLabel(dep.campusId) }}</strong>
                  <span v-if="deptReference" class="admin-object-extra">当前科室：{{ displayStatus(deptReference.status) }}</span>
                </div>
              </div>
              <div v-if="cat.departments.length" class="admin-picker" aria-label="已配置的科室与院区">
                <button
                  v-for="x in cat.departments"
                  :key="x.departmentId + ':' + x.campusId"
                  class="ghost"
                  type="button"
                  :class="{ chosen: dep.id === x.departmentId && dep.campusId === (x.campusId || 'east') }"
                  :aria-pressed="dep.id === x.departmentId && dep.campusId === (x.campusId || 'east')"
                  @click="fillDep(x)"
                >
                  {{ x.name }} · {{ campusLabel(x.campusId) }}<small>{{ displayStatus(x.status) }}</small>
                </button>
              </div>
              <p v-else class="admin-empty">尚无科室配置，可在下方填写。</p>
            </div>
            <form
              class="admin-editor"
              @submit.prevent="
                preview('/admin/departments/' + encodeURIComponent(dep.id), 'PUT', dep, dep.name + ' / ' + dep.campusId + ' / ' + dep.status)
              "
            >
              <fieldset class="admin-fieldset">
                <legend>科室基本信息</legend>
                <p id="admin-dep-status-help" class="admin-caption">科室启停适用于所有院区。</p>
                <div class="fields admin-fields">
                  <label>科室编号<input required v-model="dep.id" /></label>
                  <label>科室名<input required v-model="dep.name" /></label>
                  <label>
                    状态
                    <select v-model="dep.status" aria-label="状态" aria-describedby="admin-dep-status-help">
                      <option value="ACTIVE">启用</option>
                      <option value="INACTIVE">停用</option>
                    </select>
                  </label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>院区报到指引</legend>
                <p id="admin-dep-guide-help" class="admin-caption">仅更新选定院区的报到信息，不影响其他院区。</p>
                <div class="fields admin-fields admin-fields-location">
                  <label>
                    院区
                    <select v-model="dep.campusId" aria-label="院区">
                      <option v-for="c in campuses" :key="c.campusId" :value="c.campusId">{{ c.name }}</option>
                    </select>
                  </label>
                  <label class="wide">
                    默认指引
                    <input required v-model="dep.guide" aria-describedby="admin-dep-guide-help" placeholder="报到地点｜提前几分钟｜咨询渠道" />
                  </label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>接诊范围与限制</legend>
                <div class="fields admin-fields admin-fields-pair">
                  <label>接诊范围<input v-model="dep.scope" /></label>
                  <label>接诊限制<input v-model="dep.limits" /></label>
                </div>
              </fieldset>
              <div class="admin-editor-actions"><span>先预览，再确认保存。</span><button class="admin-preview">预览科室变更</button></div>
            </form>
          </section>

          <section v-if="currentSection === 'doctor'" class="admin-task">
            <div class="admin-object">
              <div class="admin-object-head">
                <div>
                  <h3>选择医生</h3>
                  <p class="admin-caption">选择已有医生带入资料，或填写新医生编号。</p>
                </div>
                <div class="admin-current">
                  <span>正在编辑</span><strong>{{ dr.name || dr.id || "未选择医生" }}</strong>
                  <span v-if="dr.id" class="admin-object-extra">{{ departmentLabel(dr.departmentId) }}</span>
                </div>
              </div>
              <div v-if="cat.doctors.length" class="admin-picker" aria-label="已有医生">
                <button
                  v-for="x in cat.doctors"
                  :key="x.doctorId"
                  class="ghost"
                  type="button"
                  :class="{ chosen: dr.id === x.doctorId }"
                  :aria-pressed="dr.id === x.doctorId"
                  @click="Object.assign(dr, { id: x.doctorId, name: x.name, scope: x.scope, departmentId: x.departmentId })"
                >{{ x.name }}</button>
              </div>
            </div>
            <form
              class="admin-editor"
              @submit.prevent="preview('/admin/doctors/' + encodeURIComponent(dr.id), 'PUT', dr, dr.name + ' / ' + dr.scope)"
            >
              <fieldset class="admin-fieldset">
                <legend>医生基本信息</legend>
                <div class="fields admin-fields">
                  <label>医生编号<input required v-model="dr.id" /></label>
                  <label>医生名<input required v-model="dr.name" /></label>
                  <label>科室编号<input required v-model="dr.departmentId" /></label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>接诊范围</legend>
                <div class="fields admin-fields">
                  <label class="admin-wide">接诊范围<input required v-model="dr.scope" /></label>
                </div>
              </fieldset>
              <div class="admin-editor-actions"><span>先预览，再确认保存。</span><button class="admin-preview">预览医生变更</button></div>
            </form>
          </section>

          <section v-if="currentSection === 'rule'" class="admin-task">
            <form
              class="admin-editor"
              @submit.prevent="
                preview(
                  '/admin/rules', 'POST',
                  {
                    ...(rule.ruleId ? { ruleId: rule.ruleId } : {}),
                    departmentId: rule.departmentId,
                    tags: rule.tags.split(/[,，、]/).map((t) => t.trim()).filter(Boolean),
                    reason: rule.reason,
                  },
                  '保存导诊规则草稿',
                )
              "
            >
              <fieldset class="admin-fieldset">
                <legend>配置所属科室与规则</legend>
                <div class="fields admin-fields admin-fields-pair">
                  <label>科室编号<input required v-model="rule.departmentId" /></label>
                  <label>现有规则编号（可空）<input v-model="rule.ruleId" placeholder="留空为新建" /></label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>编辑匹配内容</legend>
                <div class="fields admin-fields admin-fields-pair">
                  <label>标签与同义词<input required v-model="rule.tags" placeholder="用逗号分隔" /></label>
                  <label>匹配理由<input required v-model="rule.reason" /></label>
                </div>
              </fieldset>
              <div class="admin-editor-actions"><span>草稿不参与患者端匹配。</span><button class="admin-preview">预览草稿</button></div>
            </form>
            <h3 class="admin-subtitle">规则版本与发布</h3>
            <p v-if="!rules.length" class="admin-empty">尚无规则版本。</p>
            <div v-for="r in rules" :key="r.ruleId + ':' + r.version" class="admin-rule-row">
              <span>
                <strong>{{ r.tags }}</strong> <span class="admin-status">{{ displayStatus(r.status) }}</span>
                <small>{{ departmentLabel(r.departmentId) }} · {{ r.ruleId }} · v{{ r.version }}</small>
              </span>
              <button
                v-if="r.status === 'DRAFT'"
                type="button"
                @click="preview('/admin/rules/' + r.ruleId + '/publish', 'POST', { version: r.version }, '发布 ' + r.tags)"
              >预览发布</button>
            </div>
          </section>

          <section v-if="currentSection === 'publish'" class="admin-task">
            <form class="admin-editor" @submit.prevent="createSchedule">
              <fieldset class="admin-fieldset">
                <legend>医生、院区与日期</legend>
                <p class="admin-caption">每次发布一位医生的排班。同一院区、同一时段可安排多位医生，分别设置号源容量。</p>
                <p id="admin-schedule-date-note" class="admin-caption">排班日期：<strong>{{ displayDay(sc.date) || "未选择" }}</strong>。时间均为北京时间。</p>
                <div class="fields admin-fields">
                  <label>
                    医生
                    <select required v-model="sc.doctorId" aria-label="医生">
                      <option v-for="d in cat.doctors" :key="d.doctorId" :value="d.doctorId">{{ d.name }}</option>
                    </select>
                  </label>
                  <label>
                    院区
                    <select v-model="sc.campusId" aria-label="院区">
                      <option v-for="c in campuses" :key="c.campusId" :value="c.campusId">{{ c.name }}</option>
                    </select>
                  </label>
                  <label>日期<input required type="date" aria-label="日期" aria-describedby="admin-schedule-date-note" v-model="sc.date" /></label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>出诊时段与号源</legend>
                <div class="fields admin-fields admin-fields-four">
                  <label>开始<input required type="time" v-model="sc.start" /></label>
                  <label>结束<input required type="time" v-model="sc.end" /></label>
                  <label>容量<input required type="number" min="1" v-model="sc.capacity" /></label>
                  <label>费用（分）<input required type="number" min="0" v-model="sc.fee" /></label>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>退改规则与报到指引</legend>
                <div class="fields admin-fields admin-fields-pair">
                  <label>退号截止（当日）<input required type="time" v-model="sc.cancel" /></label>
                  <label>改约截止（当日）<input required type="time" v-model="sc.reschedule" /></label>
                  <label class="admin-wide">覆盖指引（可空）<input v-model="sc.override" placeholder="留空则继承院区科室默认值" /></label>
                </div>
              </fieldset>
              <div class="admin-editor-actions"><span>核对时段、费用与退改截止后再保存。</span><button class="admin-preview">预览新排班</button></div>
            </form>
          </section>

          <section v-if="currentSection === 'adjust'" class="admin-task">
            <p v-if="!cat.schedules.length" class="admin-empty">当前没有可调整的排班时段。</p>
            <form class="admin-editor" @submit.prevent="run(editSchedule)">
              <fieldset class="admin-fieldset">
                <legend>选择已发布时段</legend>
                <div class="fields admin-fields">
                  <label class="admin-wide">
                    排班时段
                    <select required v-model="change.key" aria-label="排班时段">
                      <option value="">请选择</option>
                      <option v-for="s in cat.schedules" :key="s.slotId" :value="s.slotId">
                        {{ displayDay(s.day) }} · {{ campusLabel(s.campusId) }} · {{ doctorLabel(s.doctorId) }} · {{ s.slotId }}（v{{ s.version }}）
                      </option>
                    </select>
                  </label>
                </div>
                <div v-if="selectedSchedule" class="admin-current">
                  <span>当前状态</span><strong>{{ displayStatus(selectedSchedule.status) || "未知" }}</strong>
                  <span class="admin-object-extra">容量 {{ selectedSchedule.capacity }} · v{{ selectedSchedule.version }}</span>
                </div>
              </fieldset>
              <fieldset class="admin-fieldset">
                <legend>编辑变更项</legend>
                <div class="fields admin-fields admin-fields-pair">
                  <label>
                    变更项
                    <select v-model="change.mode" aria-label="变更项">
                      <option value="capacity">容量</option>
                      <option value="status">开放状态</option>
                      <option value="guide">覆盖指引</option>
                      <option value="cut">退改截止</option>
                    </select>
                  </label>
                  <label v-if="change.mode === 'capacity'">新容量<input type="number" min="1" required v-model="change.capacity" aria-describedby="admin-capacity-note" /></label>
                  <label v-else-if="change.mode === 'guide'">完整指引<input v-model="change.value" placeholder="留空清除，恢复默认" /></label>
                  <label v-else-if="change.mode === 'cut'">新的两项截止<input type="datetime-local" required v-model="change.cut" /></label>
                  <label v-else>
                    状态
                    <select v-model="change.status" aria-label="状态">
                      <option value="OPEN">开放新约</option>
                      <option value="CLOSED">停止新约（保留已有号）</option>
                    </select>
                  </label>
                </div>
              </fieldset>
              <p v-if="change.mode === 'capacity'" id="admin-capacity-note" class="admin-caption">新容量是本时段的总号数，不是余号；已预约及有效暂锁的号源仍占用容量。</p>
              <div class="admin-editor-actions"><span>预览将保留当前排班版本。</span><button class="admin-preview">预览排班调整</button></div>
            </form>
          </section>
        </div>

        <div v-show="currentSection === 'report'" ref="reportRegion" id="admin-pane-report" class="admin-report">
          <ClinicalReport />
        </div>
      </div>
    </div>
  </section>
</template>

<style src="./admin-workspace-v11.css"></style>
