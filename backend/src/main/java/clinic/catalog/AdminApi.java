package clinic.catalog;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import clinic.schedule.*;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 维护目录与排班的管理入口，仅对管理岗位开放；门诊医生的接诊权限不能用来修改号源。 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminApi {
  final Data d;
  final Identity i;
  final Slots s;

  public AdminApi(Data d, Identity i, Slots s) {
    this.d = d;
    this.i = i;
    this.s = s;
  }

  String guide(Map<String, Object> b, String key, boolean nullable) {
    if (nullable && b.get(key) == null) return null;
    String x = req(b, key, 700);
    if (Arrays.stream(x.split("[|｜;；\n]", -1)).map(String::strip).filter(String::isBlank).count()
            > 0
        || x.split("[|｜;；\n]", -1).length < 3) throw Problem.bad(key + "（报到点｜到达要求｜咨询方式）");
    return x;
  }

  @GetMapping("/catalog")
  ResponseEntity<?> catalog(HttpServletRequest r) {
    i.actor(r).staff();
    return ok(
        m(
            "departments",
            d.db.queryForList(
                "select dp.id as departmentId,dp.name,dp.scope,dp.limits_text as"
                    + " limits,dp.status,dp.version,g.campus_id as campusId,g.guide from department"
                    + " dp left join dept_guide g on g.department_id=dp.id order by"
                    + " dp.id,g.campus_id"),
            "doctors",
            d.db.queryForList(
                "select id as doctorId,department_id as departmentId,name,scope,version from doctor"
                    + " order by id"),
            "schedules",
            d.db.queryForList(
                "select sc.id as scheduleId, sc.doctor_id as doctorId,sc.campus_id as"
                    + " campusId,sc.local_day as day,sc.status,sc.version,sc.guide_override as"
                    + " guideOverride,s.id as slotId,s.capacity from schedule sc join slot s on"
                    + " s.schedule_id=sc.id order by sc.local_day desc,s.id limit 200")));
  }

  /** 同时维护科室资料和所选院区的默认报到指引。停用影响新约，不删除已发生的预约。 */
  @PutMapping("/departments/{id}")
  ResponseEntity<?> department(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return ok(
        d.tx.execute(
            t -> {
              String c = req(b, "campusId", 48),
                  name = req(b, "name", 80),
                  status = req(b, "status", 16),
                  g = guide(b, "guide", false);
              if (id.length() > 48 || !Set.of("ACTIVE", "INACTIVE").contains(status))
                throw Problem.bad("id / status");
              d.one("select id from campus where id=?", c);
              String limits = st(b, "limits"), scope = st(b, "scope");
              if (limits.length() > 400 || scope.length() > 400)
                throw Problem.bad("limits / scope");
              var prior = d.db.queryForList("select * from department where id=? for update", id);
              if (prior.isEmpty())
                d.db.update(
                    "insert into department values(?,?,?,?,?,1)", id, name, scope, limits, status);
              else
                d.db.update(
                    "update department set name=?,limits_text=?,scope=?,status=?,version=version+1"
                        + " where id=?",
                    name,
                    limits,
                    b.containsKey("scope") ? scope : prior.get(0).get("scope"),
                    status,
                    id);
              d.db.update(
                  "insert into dept_guide values(?,?,?) on duplicate key update guide=?",
                  id,
                  c,
                  g,
                  g);
              int v =
                  ((Number) d.one("select version from department where id=?", id).get("version"))
                      .intValue();
              d.audit(a.id(), "DEPARTMENT", id, v);
              return m("departmentId", id, "version", v, "status", status);
            }));
  }

  @PutMapping("/doctors/{id}")
  ResponseEntity<?> doctor(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return ok(
        d.tx.execute(
            t -> {
              String dep = req(b, "departmentId", 48),
                  name = req(b, "name", 80),
                  scope = req(b, "scope", 400);
              if (id.length() > 48) throw Problem.bad("doctorId");
              d.one("select id from department where id=? for share", dep);
              var olds = d.db.queryForList("select * from doctor where id=? for update", id);
              if (!olds.isEmpty()
                  && !dep.equals(olds.get(0).get("department_id"))
                  && d.exists("select id from schedule where doctor_id=?", id))
                throw Problem.conflict("DOCTOR_SCHEDULE_EXISTS", "已有排班的医生不能直接跨科迁移。");
              d.db.update(
                  "insert into doctor values(?,?,?,?,1) on duplicate key update"
                      + " name=?,scope=?,department_id=?,version=version+1",
                  id,
                  dep,
                  name,
                  scope,
                  name,
                  scope,
                  dep);
              int v =
                  ((Number) d.one("select version from doctor where id=?", id).get("version"))
                      .intValue();
              d.audit(a.id(), "DOCTOR", id, v);
              return m("doctorId", id, "version", v);
            }));
  }

  void cut(LocalDateTime c, LocalDateTime re, LocalDateTime earliest) {
    if (c.isAfter(earliest) || re.isAfter(earliest)) throw Problem.bad("退改截止不得晚于最早时段开始");
  }

  /** 发布一份排班和它的多个时段。所有时段校验通过才提交，避免出现只有一半时段的排班。 */
  @PostMapping("/schedules")
  ResponseEntity<?> create(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return reply(
        201,
        "OK",
        d.tx.execute(
            t -> {
              String doc = req(b, "doctorId", 48), campus = req(b, "campusId", 48);
              var day = LocalDate.parse(req(b, "date", 10));
              var c = parseTime(req(b, "cancelCutoff", 50));
              var re = parseTime(req(b, "rescheduleCutoff", 50));
              var g = guide(b, "guideOverride", true);
              d.one("select id from campus where id=?", campus);
              d.one("select id from doctor where id=? for update", doc);
              if (!(b.get("slots") instanceof List<?> slots)
                  || slots.isEmpty()
                  || slots.size() > 50) throw Problem.bad("slots");
              String id = id("sc");
              d.db.update(
                  "insert into schedule values(?,?,?,?,'OPEN',?,?,?,1)",
                  id,
                  doc,
                  campus,
                  day,
                  c,
                  re,
                  g);
              var ids = new ArrayList<String>();
              for (var part : slots) {
                if (!(part instanceof Map<?, ?>)) throw Problem.bad("slots");
                var x = (Map<String, Object>) part;
                var start = parseTime(req(x, "startsAt", 50));
                var end = parseTime(req(x, "endsAt", 50));
                int cap = integer(x, "capacity", 1, 10000), fee = integer(x, "fee", 0, 10000000);
                if (!start.isBefore(end)
                    || !day.equals(start.plusHours(8).toLocalDate())
                    || !start.isAfter(d.now())) throw Problem.bad("startsAt / endsAt");
                cut(c, re, start);
                if (d.exists(
                    "select s.id from slot s join schedule sc on sc.id=s.schedule_id where"
                        + " sc.doctor_id=? and s.starts_at<? and s.ends_at>?",
                    doc,
                    end,
                    start)) throw Problem.conflict("SCHEDULE_OVERLAP", "与该医生已有时段重叠（含其他院区）。");
                String sid = id("s");
                d.db.update("insert into slot values(?,?,?,?,?,?)", sid, id, start, end, cap, fee);
                ids.add(sid);
              }
              d.audit(a.id(), "SCHEDULE_CREATE", id, 1);
              return m("scheduleId", id, "slotIds", ids, "version", 1);
            }));
  }

  /** 修改排班时核对页面读取的版本号；他人已更新就提示刷新，不把旧页面覆盖到新数据上。 */
  @PatchMapping("/schedules/{id}")
  ResponseEntity<?> edit(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return ok(
        d.tx.execute(
            t -> {
              var sc = d.one("select * from schedule where id=? for update", id);
              int v = integer(b, "version", 1, Integer.MAX_VALUE);
              if (v != ((Number) sc.get("version")).intValue())
                throw Problem.conflict("VERSION_CONFLICT", "版本已改变，请刷新。");
              if (Collections.disjoint(
                  b.keySet(),
                  Set.of(
                      "capacity", "status", "cancelCutoff", "rescheduleCutoff", "guideOverride")))
                throw Problem.bad("无变更项");
              var ids =
                  d.db.queryForList(
                      "select id from slot where schedule_id=? order by id for update",
                      String.class,
                      id);
              var c =
                  b.containsKey("cancelCutoff")
                      ? parseTime(req(b, "cancelCutoff", 50))
                      : stamp(sc.get("cancel_cutoff"));
              var re =
                  b.containsKey("rescheduleCutoff")
                      ? parseTime(req(b, "rescheduleCutoff", 50))
                      : stamp(sc.get("reschedule_cutoff"));
              cut(
                  c,
                  re,
                  stamp(
                      d.one("select min(starts_at) as start from slot where schedule_id=?", id)
                          .get("start")));
              String status = b.containsKey("status") ? req(b, "status", 16) : st(sc, "status");
              if (!Set.of("OPEN", "CLOSED").contains(status)) throw Problem.bad("status");
              if (b.containsKey("capacity")) {
                String sid = req(b, "slotId", 48);
                if (!ids.contains(sid)) throw Problem.bad("slotId");
                int cap = integer(b, "capacity", 1, 10000);
                var info = s.get(sid);
                int used =
                    ((Number) info.get("capacity")).intValue()
                        - ((Number) info.get("remaining")).intValue();
                // 例如 5 个名额已有 3 笔预约和 1 个暂锁，容量至少是 4，不能缩到 3。
                if (cap < used) throw Problem.conflict("CAPACITY_OCCUPIED", "容量小于有效预约与暂锁之和。");
                d.db.update("update slot set capacity=? where id=?", cap, sid);
              }
              Object guide =
                  b.containsKey("guideOverride")
                      ? guide(b, "guideOverride", true)
                      : sc.get("guide_override");
              d.db.update(
                  "update schedule set"
                      + " status=?,cancel_cutoff=?,reschedule_cutoff=?,guide_override=?,version=version+1"
                      + " where id=?",
                  status,
                  c,
                  re,
                  guide,
                  id);
              d.audit(a.id(), "SCHEDULE_UPDATE", id, v + 1);
              return m("scheduleId", id, "status", status, "version", v + 1);
            }));
  }
}
