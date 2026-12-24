<script setup>
import { ref, reactive, onMounted, watch } from "vue";
import { auth, api, query, fmt, day, isLoginNotice } from "../api/http";
defineProps({showPeople: Boolean});
const emit = defineEmits(["favorites", "record", "slot"]);
const own = ref([]),
  pending = ref([]),
  grants = ref([]),
  subs = ref([]),
  msgs = ref([]),
  note = ref(""),
  busy = ref(false),
  approving = ref(null),
  chosen = ref([]),
  ends = ref(""),
  unread = ref(false);
const ALL = ["READ", "BOOK", "SUBSCRIBE", "CANCEL", "RESCHEDULE"],
  labels = {
    READ: "查阅",
    BOOK: "预约",
    SUBSCRIBE: "候补",
    CANCEL: "退号",
    RESCHEDULE: "改约",
    ACTIVE: "有效",
    WITHDRAWN: "已退出",
    SATISFIED: "已满足",
    WAITING: "等待中",
    EXPIRED: "已到期",
    REVOKED: "已撤销",
    BOOKED: "预约成功",
    CANCELLED: "预约已取消",
    RESCHEDULED: "改约成功",
    SLOT_AVAILABLE: "有余号提醒",
  };
const request = reactive({ patientId: "", scope: [...ALL], date: day(7) });
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  note.value = "";
  try {
    await fn();
  } catch (e) {
    if (!isLoginNotice(e)) note.value = e.message;
  } finally {
    busy.value = false;
  }
}
// 常用就诊人、待审批项、已授权项和站内消息是四组数据，不能用“已经加为常用”推断拥有某个权限。
async function reload() {
  if (auth.user?.role !== "PATIENT") return;
  const [a, b, c, n] = await Promise.all([
    api("/patients"),
    api("/grant-requests?status=PENDING"),
    api("/grants"),
    api("/messages" + query({ unread: unread.value })),
  ]);
  own.value = a.items;
  pending.value = b.items;
  grants.value = c.items;
  msgs.value = n.items;
  subs.value = [];
  if (
    auth.patient &&
    own.value
      .find((x) => x.patientId === auth.patient)
      ?.scope.includes("SUBSCRIBE")
  )
    subs.value = (
      await api("/subscriptions" + query({ patientId: auth.patient }))
    ).items;
}
// 申请成功只代表对方可以审批；只有本人确认了范围与期限，代办权限才可能生效。
async function apply() {
  await api("/grant-requests", "POST", {
    patientId: request.patientId,
    scope: request.scope,
    expiresAt: request.date + "T23:59:59+08:00",
  });
  note.value = "已提交；在对方确认前你没有代办权限。";
  await reload();
}
function edit(x) {
  approving.value = x;
  chosen.value = [...x.scope];
  ends.value = x.expiresAt;
}
async function approve() {
  await api("/grants", "POST", {
    applicationId: approving.value.applicationId,
    scope: chosen.value,
    expiresAt: ends.value,
  });
  approving.value = null;
  note.value = "授权已生效。";
  await reload();
}
async function revoke(id) {
  await api("/grants/" + id, "DELETE");
  await reload();
  emit("favorites");
  note.value = "已撤销，代办人失去相应办理权限。";
}
async function save(id) {
  await api("/patients", "POST", { grantId: id });
  await reload();
  emit("favorites");
  note.value = "已加入常用就诊人，请在页顶切换。";
}
// 把消息标成已读不等于能够看预约，打开时还会请求受权限保护的记录。
async function textMsg(m) {
  await api("/messages/" + m.messageId, "PATCH", { read: true });
  if (m.kind === "SLOT_AVAILABLE") emit("slot", m.refId);
  else {
    await api("/appointments/" + m.refId);
    emit("record", m.refId);
  }
  await reload();
}
watch(
  () => [auth.patient, unread.value],
  () => run(reload),
);
onMounted(() => run(reload));
</script>
<template>
  <section class="panel account-workspace" aria-labelledby="account-services-title">
    <div class="flow-head">
      <div><h2 id="account-services-title">账户服务</h2><p>按当前账号和实际就诊人查看消息及授权。</p></div>
      <button v-if="auth.user?.role === 'PATIENT'" class="ghost" @click="run(reload)">刷新个人工作台</button>
    </div>
    <p v-if="!auth.user" class="empty-state">请先登录查看个人工作台。</p>
    <div v-else-if="auth.user.role === 'PATIENT'" class="account-flow">
      <details id="manage-people" class="account-block account-people" :open="showPeople || undefined">
        <summary>代办授权与常用就诊人</summary>
        <p class="context-note">
          本账号：{{ auth.user.accountId }}，本人的就诊人编号：{{
            own.find((x) => x.self)?.patientId
          }}。请向已知的模拟就诊人发起申请（如 p01）。
        </p>
        <form class="fields" @submit.prevent="run(apply)">
          <label
            >实际就诊人编号<input
              required
              v-model.trim="request.patientId"
              placeholder="p01" /></label
          ><label
            >到期日<input type="date" required v-model="request.date" /></label
          >
          <fieldset class="request-scope">
            <legend>申请范围</legend>
            <div class="request-options">
              <label class="check" v-for="sc in ALL" :key="sc">
                <input type="checkbox" v-model="request.scope" :value="sc" />{{ labels[sc] }}
              </label>
            </div>
          </fieldset>
          <button :disabled="!request.scope.length || busy">
            提交代办申请
          </button>
        </form>
        <h3 class="account-subtitle">待本人审批</h3>
        <p v-if="!pending.length" class="empty-state">暂无待处理申请。</p>
        <div v-for="x in pending" class="row">
          <div>
            <b>{{ x.applicant }}</b
            ><small
              >{{ x.scope.map((v) => labels[v]).join("、") }} ·
              {{ fmt(x.expiresAt) }}到期</small
            >
          </div>
          <button @click="edit(x)">核对申请</button>
        </div>
        <form v-if="approving" class="sub" @submit.prevent="run(approve)">
          <p>确认范围（只能缩小）</p>
          <div class="fields">
            <label class="check" v-for="sc in approving.scope"
              ><input type="checkbox" v-model="chosen" :value="sc" />{{
                labels[sc]
              }}</label
            ><label>到期时刻（含时区）<input v-model="ends" required /></label
            ><button :disabled="busy || !chosen.length">确认授权</button>
          </div>
        </form>
        <h3 class="account-subtitle">授权记录</h3>
        <p v-if="!grants.length" class="empty-state">暂无授权记录。</p>
        <div v-for="g in grants" class="row">
          <div>
            {{ g.proxyId }} → {{ g.patientId }} ·
            {{ labels[g.status] || g.status
            }}<small
              >{{ g.scope.map((v) => labels[v]).join("、") }} ·
              {{ fmt(g.expiresAt) }}</small
            >
          </div>
          <button
            v-if="g.status === 'ACTIVE' && g.proxyId === auth.user.accountId"
            class="ghost"
            @click="run(() => save(g.grantId))"
          >
            保存常用就诊人</button
          ><button
            v-else-if="g.status === 'ACTIVE'"
            class="danger"
            @click="run(() => revoke(g.grantId))"
          >
            撤销授权
          </button>
        </div>
      </details>
      <details class="account-block account-messages" open>
        <summary>站内消息</summary>
        <label class="check"
          ><input type="checkbox" v-model="unread" />只看未读</label
        >
        <p v-if="!msgs.length" class="empty-state">暂无消息。</p>
        <div class="row" v-for="m in msgs">
          <div>
            <b>{{ labels[m.kind] || m.kind }}</b> ·
            {{ m.isRead ? "已读" : "未读"
            }}<small>{{ fmt(m.createdAt) }}</small>
          </div>
          <button class="ghost" @click="run(() => textMsg(m))">
            {{ m.kind === "SLOT_AVAILABLE" ? "重查这个号源" : "查看预约" }}
          </button>
        </div>
      </details>
      <details class="account-block account-subscriptions">
        <summary>我的候补订阅</summary>
        <p v-if="!subs.length" class="empty-state">
          当前就诊人没有候补记录。可在满号时段的“备选与候补”登记。
        </p>
        <div class="row" v-for="s in subs">
          <span
            >{{ labels[s.status] || s.status }} · {{ s.dayFrom }} 至
            {{ s.dayTo }} · {{ s.period === "AM" ? "上午" : "下午"
            }}<small
              >{{ s.departmentId }} · {{ s.doctorId || "同科任一医生" }}</small
            ></span
          ><button
            v-if="s.status === 'WAITING'"
            class="ghost"
            @click="
              run(async () => {
                await api('/subscriptions/' + s.subscriptionId, 'DELETE');
                await reload();
              })
            "
          >
            退出订阅
          </button>
        </div>
      </details>
    </div>
    <p class="notice" role="status" v-if="note">{{ note }}</p>
  </section>
</template>
