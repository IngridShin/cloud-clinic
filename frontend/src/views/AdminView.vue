<script setup>
import { ref, reactive, onMounted, watch } from "vue";
import ClinicalReport from "./ClinicalReport.vue";
import { api, auth, day } from "../api/http";
const p = defineProps(["campuses"]);
const cat = ref({ departments: [], doctors: [], schedules: [] }),
  rules = ref([]),
  note = ref(""),
  busy = ref(false),
  ready = ref(false),
  pending = ref(null);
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
  note.value = "";
  try {
    await fn();
  } catch (e) {
    note.value = e.message;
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
  pending.value = {
    path,
    method,
    body: structuredClone(JSON.parse(JSON.stringify(body))),
    summary,
  };
  note.value = "请核对预览，确认后才会写入。";
}
async function commit() {
  const p = pending.value;
  await api(p.path, p.method, p.body);
  pending.value = null;
  await reload();
  note.value = "变更已保存并记录操作人。";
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
onMounted(bootstrap);
</script>
<template>
  <section class="panel">
    <div class="section-head">
      <span class="step">M</span>
      <div>
        <h2>门诊配置台</h2>
        <p>工作人员维护资料与号源，不能替患者确认改约。</p>
      </div>
    </div>
    <p v-if="auth.user?.role !== 'STAFF'">请使用工作人员演示账号登录。</p>
    <p v-else-if="!ready">
      正在读取当前配置，完成后即可编辑。
      <button v-if="!busy" class="ghost" @click="bootstrap">重新读取</button>
    </p>
    <template v-else
      ><details open>
        <summary>科室、院区与默认报到指引</summary>
        <p>科室启停适用于所有院区；报到指引只影响选中的院区与科室。</p>
        <div class="chips">
          <button
            class="ghost"
            v-for="x in cat.departments"
            @click="fillDep(x)"
          >
            {{ x.name }} · {{ x.campusId }} ·
            {{ x.status === "ACTIVE" ? "启用" : "停用" }}
          </button>
        </div>
        <form
          class="fields"
          @submit.prevent="
            preview(
              '/admin/departments/' + encodeURIComponent(dep.id),
              'PUT',
              dep,
              dep.name + ' / ' + dep.campusId + ' / ' + dep.status,
            )
          "
        >
          <label>科室编号<input required v-model="dep.id" /></label
          ><label>科室名<input required v-model="dep.name" /></label
          ><label
            >院区<select v-model="dep.campusId">
              <option v-for="c in campuses" :value="c.campusId">
                {{ c.name }}
              </option>
            </select></label
          ><label>接诊范围<input v-model="dep.scope" /></label
          ><label>接诊限制<input v-model="dep.limits" /></label
          ><label class="wide"
            >默认指引<input
              required
              v-model="dep.guide"
              placeholder="报到地点｜提前几分钟｜咨询渠道" /></label
          ><label
            >状态<select v-model="dep.status">
              <option value="ACTIVE">启用</option>
              <option value="INACTIVE">停用</option>
            </select></label
          ><button>预览科室变更</button>
        </form>
      </details>
      <details>
        <summary>维护医生资料</summary>
        <div class="chips">
          <button
            class="ghost"
            v-for="x in cat.doctors"
            @click="
              Object.assign(dr, {
                id: x.doctorId,
                name: x.name,
                scope: x.scope,
                departmentId: x.departmentId,
              })
            "
          >
            {{ x.name }}
          </button>
        </div>
        <form
          class="fields"
          @submit.prevent="
            preview(
              '/admin/doctors/' + encodeURIComponent(dr.id),
              'PUT',
              dr,
              dr.name + ' / ' + dr.scope,
            )
          "
        >
          <label>医生编号<input required v-model="dr.id" /></label
          ><label>科室编号<input required v-model="dr.departmentId" /></label
          ><label>医生名<input required v-model="dr.name" /></label
          ><label>接诊范围<input required v-model="dr.scope" /></label
          ><button>预览医生变更</button>
        </form>
      </details>
      <details>
        <summary>规则草稿与发布</summary>
        <p>只有已发布版本参与前台匹配。标签和同义词可并列填写。</p>
        <form
          class="fields"
          @submit.prevent="
            preview(
              '/admin/rules',
              'POST',
              {
                ...(rule.ruleId ? { ruleId: rule.ruleId } : {}),
                departmentId: rule.departmentId,
                tags: rule.tags
                  .split(/[,，、]/)
                  .map((t) => t.trim())
                  .filter(Boolean),
                reason: rule.reason,
              },
              '保存导诊规则草稿',
            )
          "
        >
          <label>科室编号<input required v-model="rule.departmentId" /></label
          ><label
            >现有规则编号（可空）<input
              v-model="rule.ruleId"
              placeholder="留空为新建" /></label
          ><label
            >标签与同义词<input
              required
              v-model="rule.tags"
              placeholder="用逗号分隔" /></label
          ><label>匹配理由<input required v-model="rule.reason" /></label
          ><button>预览草稿</button>
        </form>
        <div v-for="r in rules" class="row">
          <span
            >{{ r.tags }} / {{ r.status
            }}<small>{{ r.ruleId }} · v{{ r.version }}</small></span
          ><button
            v-if="r.status === 'DRAFT'"
            @click="
              preview(
                '/admin/rules/' + r.ruleId + '/publish',
                'POST',
                { version: r.version },
                '发布 ' + r.tags,
              )
            "
          >
            预览发布
          </button>
        </div>
      </details>
      <details>
        <summary>发布排班</summary>
        <form class="fields" @submit.prevent="createSchedule">
          <label
            >医生<select v-model="sc.doctorId">
              <option v-for="d in cat.doctors" :value="d.doctorId">
                {{ d.name }}
              </option>
            </select></label
          ><label
            >院区<select v-model="sc.campusId">
              <option v-for="c in campuses" :value="c.campusId">
                {{ c.name }}
              </option>
            </select></label
          ><label>日期<input required type="date" v-model="sc.date" /></label
          ><label>开始<input required type="time" v-model="sc.start" /></label
          ><label>结束<input required type="time" v-model="sc.end" /></label
          ><label
            >退号截止（当日）<input
              required
              type="time"
              v-model="sc.cancel" /></label
          ><label
            >改约截止（当日）<input
              required
              type="time"
              v-model="sc.reschedule" /></label
          ><label
            >容量<input
              required
              type="number"
              min="1"
              v-model="sc.capacity" /></label
          ><label
            >费用（分）<input
              required
              type="number"
              min="0"
              v-model="sc.fee" /></label
          ><label class="wide"
            >覆盖指引（可空）<input
              v-model="sc.override"
              placeholder="留空则继承院区科室默认值" /></label
          ><button>预览新排班</button>
        </form>
      </details>
      <details>
        <summary>调整容量、截止时间与覆盖指引</summary>
        <form class="fields" @submit.prevent="run(editSchedule)">
          <label
            >排班时段<select required v-model="change.key">
              <option value="">请选择</option>
              <option v-for="s in cat.schedules" :value="s.slotId">
                {{ s.day }} / {{ s.doctorId }} / {{ s.slotId }}（v{{
                  s.version
                }}）
              </option>
            </select></label
          ><label
            >变更项<select v-model="change.mode">
              <option value="capacity">容量</option>
              <option value="status">开放状态</option>
              <option value="guide">覆盖指引</option>
              <option value="cut">退改截止</option>
            </select></label
          ><label v-if="change.mode === 'capacity'"
            >新容量<input
              type="number"
              min="1"
              required
              v-model="change.capacity" /></label
          ><label v-else-if="change.mode === 'guide'"
            >完整指引<input
              v-model="change.value"
              placeholder="留空清除，恢复默认" /></label
          ><label v-else-if="change.mode === 'cut'"
            >新的两项截止<input
              type="datetime-local"
              required
              v-model="change.cut" /></label
          ><label v-else
            >状态<select v-model="change.status">
              <option value="OPEN">开放新约</option>
              <option value="CLOSED">停止新约（保留已有号）</option>
            </select></label
          ><button>预览排班调整</button>
        </form>
      </details>
      <section v-if="pending" class="warn">
        <h3>待确认：{{ pending.summary }}</h3>
        <pre>{{ JSON.stringify(pending.body, null, 2) }}</pre>
        <button :disabled="busy" @click="run(commit)">确认保存变更</button>
        <button class="ghost" @click="pending = null">放弃修改</button>
      </section></template
    >
    <p role="status" class="notice" v-if="note">{{ note }}</p>
    <ClinicalReport />
  </section>
</template>
