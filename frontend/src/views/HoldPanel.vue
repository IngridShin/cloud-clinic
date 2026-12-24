<script setup>
import { ref, onMounted, onUnmounted, watch } from "vue";
import { api, query, auth, operation, fmt, money, day, isLoginNotice } from "../api/http";
const p = defineProps(["detail", "deps"]),
  emit = defineEmits(["changed"]);
const dep = ref(p.detail.slot.departmentId),
  slots = ref([]),
  target = ref(""),
  hold = ref(null),
  seconds = ref(0),
  diff = ref(0),
  busy = ref(false),
  note = ref("");
let timer = null;
// 按服务器时钟与本机时钟的差值显示倒计时。显示为零只是提醒，锁是否有效以服务器判定为准。
function tick() {
  if (hold.value)
    seconds.value = Math.max(
      0,
      Math.ceil(
        (Date.parse(hold.value.expiresAt) - Date.now() - diff.value) / 1000,
      ),
    );
}
async function run(fn) {
  if (busy.value) return;
  busy.value = true;
  note.value = "";
  try {
    await fn();
  } catch (e) {
    if (!isLoginNotice(e)) note.value = e.message;
    if (!auth.pending) emit("changed", p.detail.appointmentId);
  } finally {
    busy.value = false;
  }
}
async function candidates() {
  if (!dep.value) {
    slots.value = [];
    return;
  }
  slots.value = (
    await api(
      "/slots" +
        query({
          departmentId: dep.value,
          from: day(0),
          to: day(30),
          size: 200,
        }),
    )
  ).items.filter((x) => x.slotId !== p.detail.slotId && x.remaining > 0);
  target.value = slots.value[0]?.slotId || "";
}
// 刷新后从预约详情的 activeHold 恢复，没有活动锁就清空旧面板，不能靠历史倒计时继续确认。
async function refresh() {
  const h = p.detail.activeHold;
  if (!h) {
    hold.value = null;
    return;
  }
  hold.value = await api("/holds/" + h.holdId);
  diff.value = Date.parse(hold.value.serverTime) - Date.now();
  tick();
}
// 分两步：start 只保留新名额；swap 由用户确认后才在服务端把旧预约换成新预约。
async function start() {
  await operation("/holds", {
    appointmentId: p.detail.appointmentId,
    targetSlotId: target.value,
  });
  emit("changed", p.detail.appointmentId);
  note.value = "已暂锁新名额；原号仍有效。";
}
async function swap() {
  const x = await operation("/holds/" + hold.value.holdId + "/confirm", {});
  hold.value = null;
  emit("changed", x.newId);
  note.value = "改约成功，已打开新预约。";
}
async function leave() {
  await api("/holds/" + hold.value.holdId, "DELETE");
  hold.value = null;
  emit("changed", p.detail.appointmentId);
  note.value = "暂锁已放弃。原号仍有效。";
}
watch(
  () => p.detail.activeHold?.holdId,
  () => run(refresh),
);
watch(
  () => p.detail.appointmentId,
  () => {
    dep.value = p.detail.slot.departmentId;
    run(async () => {
      await candidates();
      await refresh();
    });
  },
);
watch(dep, () => run(candidates));
onMounted(() => {
  run(async () => {
    await candidates();
    await refresh();
  });
  timer = setInterval(tick, 500);
});
// 离开组件时停止定时器；否则再次打开会留下多份倒计时。
onUnmounted(() => clearInterval(timer));
</script>
<template>
  <div class="reschedule">
    <div class="hold-heading">
      <h3>安全改约</h3>
      <p>先暂锁一个新号，核对后再换；暂锁失败或到期不会退掉原号。</p>
    </div>
    <div v-if="!detail.activeHold">
      <div class="fields">
        <label
          >目标科室<select v-model="dep">
            <option v-for="d in deps" :value="d.departmentId">
              {{ d.name }}
            </option>
          </select></label
        ><label
          >目标时段<select v-model="target">
            <option v-for="s in slots" :value="s.slotId">
              {{ s.doctorName }} · {{ fmt(s.startsAt) }} · {{ s.campusName }} ·
              {{ money(s.fee) }}
            </option>
          </select></label
        ><button
          :disabled="busy || !target || !!auth.pending"
          @click="run(start)"
        >
          暂锁新号
        </button>
      </div>
      <small v-if="!slots.length"
        >该科室未来30天无可选新时段，可切换科室。</small
      >
    </div>
    <div v-else-if="hold">
      <b class="hold-clock">暂锁剩余 {{ seconds }} 秒</b>
      <p>截止：{{ fmt(hold.expiresAt) }}（服务器时间）</p>
      <ul>
        <li v-for="c in hold.changes">
          {{
            {
              doctorName: "医生",
              startsAt: "开始",
              endsAt: "结束",
              fee: "费用（分）",
              campusName: "院区",
              guide: "报到点",
            }[c.field]
          }}：{{ c.field.endsWith("At") ? fmt(c.before) : c.before }} →
          {{ c.field.endsWith("At") ? fmt(c.after) : c.after }}
        </li>
      </ul>
      <button
        v-if="hold.allowedActions.includes('CONFIRM')"
        :disabled="busy || seconds === 0 || !!auth.pending"
        @click="run(swap)"
      >
        确认改约
      </button>
      <button
        v-if="hold.allowedActions.includes('ABANDON')"
        class="ghost"
        :disabled="busy || !!auth.pending"
        @click="run(leave)"
      >
        放弃暂锁，保留原号
      </button>
      <button
        v-if="seconds === 0"
        class="ghost"
        @click="emit('changed', detail.appointmentId)"
      >
        刷新预约状态
      </button>
    </div>
    <p class="notice" v-if="note">{{ note }}</p>
  </div>
</template>
