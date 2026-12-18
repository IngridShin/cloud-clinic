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
  read,
  save,
  clear,
  fmt,
  money,
  day,
} from "../api/http";
import Explore from "./Explore.vue";
import AccountCenter from "./AccountCenter.vue";
import AdminView from "./AdminView.vue";
import HoldPanel from "./HoldPanel.vue";
import "../style-extra.css";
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
const nav = computed(() =>
  auth.user?.role === "STAFF"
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
function go(t) {
  detail.value = null;
  confirmCancel.value = false;
  router.push("/" + t);
}
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  notice.value = "";
  try {
    await fn();
  } catch (e) {
    notice.value = e.message || String(e);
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
  if (!auth.user || auth.user.role === "STAFF") return;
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
  if (tab() === "records" && typeof route.query.id === "string" && auth.user)
    await opened(route.query.id);
}
async function login() {
  const data = await api("/sessions", "POST", credentials);
  if (auth.user?.accountId && auth.user.accountId !== data.accountId) {
    clear();
    finish();
    selected.value = null;
  }
  auth.user = data;
  save("auth", data);
  credentials.password = "";
  loginOpen.value = false;
  await favorites();
  await appointments();
  if (data.role === "STAFF") go("admin");
  notice.value = "已登录 " + data.name;
}
async function logout() {
  try {
    await api("/sessions", "DELETE");
  } catch (e) {
    if (e.status !== 401) throw e;
  }
  clear();
  auth.user = null;
  auth.patient = "";
  auth.pending = null;
  records.value = [];
  detail.value = selected.value = null;
  patients.value = [];
  go("");
  notice.value = "已退出，草稿和操作键已清除。";
}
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
  if (!auth.user) loginOpen.value = true;
}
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
async function slotFromMessage(id) {
  const s = await api("/slots/" + encodeURIComponent(id));
  go("");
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
  },
);
onMounted(() => run(init));
</script>
<template>
  <header>
    <div class="shell bar">
      <div class="brand">
        <span class="brandmark">云</span>
        <div><strong>云脑诊疗</strong><small>门诊预约服务台</small></div>
      </div>
      <div class="user">
        <span v-if="auth.user">{{ auth.user.name }}</span
        ><button
          v-if="auth.user"
          class="ghost"
          :disabled="busy"
          @click="run(logout)"
        >
          退出</button
        ><button v-else @click="loginOpen = true">登录演示账号</button>
      </div>
    </div>
  </header>
  <main class="shell">
    <div class="eyebrow">CLOUD CLINIC / 课程模拟</div>
    <h1>门诊预约工作台</h1>
    <p class="lead">
      先选合适的科室和到院时间，再核对信息。仅使用虚构资料，不提供诊断或支付。
    </p>
    <nav>
      <button
        v-for="n in nav"
        :key="n[0]"
        :class="{ active: tab() === n[0] }"
        @click="go(n[0])"
      >
        {{ n[1] }}
      </button>
    </nav>
    <div v-if="auth.user?.role === 'PATIENT'" class="who">
      <b>实际就诊人</b
      ><select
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
    <section v-if="loginOpen" class="panel">
      <h2>登录演示账号</h2>
      <p>
        本人 demo01、代办人 demo02、工作人员 staff。口令由项目运行者在本机配置。
      </p>
      <form class="fields" @submit.prevent="run(login)">
        <label
          >账号<input
            v-model="credentials.account"
            required
            autocomplete="username" /></label
        ><label
          >口令<input
            v-model="credentials.password"
            type="password"
            autocomplete="current-password"
            required /></label
        ><button :disabled="busy">登录</button
        ><button type="button" class="ghost" @click="loginOpen = false">
          返回
        </button>
      </form>
    </section>
    <section v-if="!tab()" class="panel">
      <div class="section-head">
        <span class="step">01</span>
        <div>
          <h2>筛选号源</h2>
          <p>日期以院区当地时间为准。</p>
        </div>
      </div>
      <form class="fields" @submit.prevent="run(list)">
        <label
          >科室<select
            aria-label="科室"
            ref="departmentSelect"
            v-model="filters.departmentId"
          >
            <option v-for="d in deps" :value="d.departmentId">
              {{ d.name }}
            </option>
          </select></label
        ><label
          >起始日期<input type="date" v-model="filters.from" required /></label
        ><label
          >结束日期<input type="date" v-model="filters.to" required /></label
        ><label
          >院区<select v-model="filters.campusId">
            <option value="">全部院区</option>
            <option v-for="c in campuses" :value="c.campusId">
              {{ c.name }}
            </option>
          </select></label
        ><label
          >医生<select v-model="filters.doctorId">
            <option value="">全部医生</option>
            <option v-for="d in docs" :value="d.doctorId">{{ d.name }}</option>
          </select></label
        ><label
          >时段<select v-model="filters.period">
            <option value="">全天</option>
            <option value="AM">上午</option>
            <option value="PM">下午</option>
          </select></label
        ><label
          >费用上限（分）<input
            type="number"
            v-model="filters.feeMax"
            min="0"
            placeholder="不限" /></label
        ><button :disabled="busy">查找号源</button>
      </form>
      <div class="cards">
        <article v-for="s in slots" :key="s.slotId" class="card">
          <div class="meta">{{ s.campusName }} · {{ s.departmentName }}</div>
          <h3>{{ s.doctorName }}</h3>
          <b>{{ fmt(s.startsAt) }}</b>
          <p>
            {{ money(s.fee) }} ·
            {{ s.remaining ? "剩余 " + s.remaining + " 个名额" : "已满" }}
          </p>
          <button
            v-if="s.remaining"
            :disabled="busy || !!auth.pending"
            @click="select(s)"
          >
            选择时段</button
          ><button v-else class="ghost" @click="showFull(s)">备选与候补</button>
        </article>
        <p v-if="!slots.length">这些条件下暂无可显示的排班。</p>
      </div>
    </section>
    <Explore
      v-if="!tab()"
      :filters="filters"
      :deps="deps"
      :docs="docs"
      :slots="slots"
      :full="full"
      :lookup-pending="busy"
      @department="
        (v) => {
          filters.departmentId = v;
          notice = '已选科室，返回上方查看相应号源。';
        }
      "
      @ai-manual="departmentSelect?.focus()"
      @ai-choose="chooseSemanticDepartment"
      @select="select"
      @login="loginOpen = true"
    />
    <section v-if="!tab() && selected" class="panel">
      <h2>预约前核对</h2>
      <p>
        实际就诊人：{{
          patients.find((x) => x.patientId === auth.patient)?.name || "请先登录"
        }}
      </p>
      <p>
        {{ selected.campusName }} · {{ selected.departmentName }} ·
        {{ selected.doctorName }} · {{ fmt(selected.startsAt) }} ·
        {{ money(selected.fee) }}
      </p>
      <p>报到指引：{{ selected.guide }}</p>
      <p>
        退号截止：{{ fmt(selected.cancelCutoff) }}；改约截止：{{
          fmt(selected.rescheduleCutoff)
        }}
      </p>
      <button
        :disabled="busy || !auth.patient || !!auth.pending"
        @click="run(book)"
      >
        确认预约
      </button>
      <button
        class="ghost"
        @click="
          selected = null;
          save('draft', null);
        "
      >
        返回筛选
      </button>
    </section>
    <section v-if="tab() === 'records'" class="panel">
      <h2>我的预约</h2>
      <p v-if="!records.length">暂无记录；请检查已登录账号和就诊人。</p>
      <div v-for="a in records" :key="a.appointmentId" class="row">
        <span
          ><b>{{ label[a.status] || a.status }}</b
          ><small>{{ a.appointmentId }}</small></span
        ><button class="ghost" @click="run(() => opened(a.appointmentId))">
          查看报到卡
        </button>
      </div>
      <div v-if="detail" class="sub">
        <h3>报到卡 · {{ label[detail.status] }}</h3>
        <p>
          {{ detail.slot.campusName }} · {{ detail.slot.doctorName }} ·
          {{ fmt(detail.slot.startsAt) }}
        </p>
        <p>{{ detail.guide }}</p>
        <p>
          退号截止 {{ fmt(detail.cancelCutoff) }} / 改约截止
          {{ fmt(detail.rescheduleCutoff) }}
        </p>
        <button
          v-if="detail.status === 'ACTIVE' && !confirmCancel"
          class="danger"
          @click="confirmCancel = true"
        >
          退号
        </button>
        <div v-if="confirmCancel">
          <p>退号会释放当前名额，不能撤销。</p>
          <button :disabled="busy || !!auth.pending" @click="run(cancel)">
            确认退号
          </button>
          <button class="ghost" @click="confirmCancel = false">保留预约</button>
        </div>
        <HoldPanel
          v-if="detail.status === 'ACTIVE'"
          :key="detail.appointmentId"
          :detail="detail"
          :deps="deps"
          @changed="
            (id) =>
              run(async () => {
                await opened(id);
                await appointments();
                await list();
              })
          "
        />
      </div>
    </section>
    <AccountCenter
      v-if="tab() === 'account'"
      @favorites="run(favorites)"
      @record="(id) => run(() => recordFromMessage(id))"
      @slot="(id) => run(() => slotFromMessage(id))"
    /><AdminView v-if="tab() === 'admin'" :campuses="campuses" />
    <footer>单院多院区 · 实训模拟系统 · 费用仅展示</footer>
  </main>
</template>
