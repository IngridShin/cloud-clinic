package clinic.schedule;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 在现有排班数据上提供医生比较和满号备选，只返回选择，不在这里创建预约或暂锁。 */
@RestController
@RequestMapping("/api/v1")
public class ExploreApi {
  final Data d;
  final Slots s;

  public ExploreApi(Data d, Slots s) {
    this.d = d;
    this.s = s;
  }

  List<Map<String, Object>> candidates(Map<String, String> p) {
    var q = new HashMap<>(p);
    q.put("size", "200");
    var all = new ArrayList<Map<String, Object>>();
    for (int n = 1; ; n++) {
      q.put("page", String.valueOf(n));
      var v = s.list(q);
      var items = (List<Map<String, Object>>) v.get("items");
      all.addAll(items);
      if (items.size() < 200 || all.size() >= ((Number) v.get("total")).intValue()) break;
    }
    return all;
  }

  /** 比较同科医生在筛选条件下的最早可约时间等信息；不能拿两个不同科的医生直接作此比较。 */
  @GetMapping("/comparisons")
  ResponseEntity<?> compare(
      @RequestParam List<String> doctorIds, @RequestParam Map<String, String> p) {
    var ids = doctorIds.stream().distinct().toList();
    if (ids.size() < 2 || ids.size() > 6) throw Problem.bad("doctorIds（同科2至6人）");
    String dep = null;
    var out = new ArrayList<Map<String, Object>>();
    for (String id : ids) {
      var dr =
          d.one(
              "select dr.department_id as departmentId,dr.name,coalesce(nullif(dr.scope,''),'待咨询')"
                  + " as scope from doctor dr join department dp on dp.id=dr.department_id where"
                  + " dr.id=? and dp.status='ACTIVE'",
              id);
      if (dep == null) dep = st(dr, "departmentId");
      if (!dep.equals(dr.get("departmentId"))) throw Problem.bad("doctorIds（必须同科）");
      var f = new HashMap<>(p);
      f.put("departmentId", dep);
      f.put("doctorId", id);
      var slots = candidates(f);
      var next =
          slots.stream().filter(x -> ((Number) x.get("remaining")).intValue() > 0).findFirst();
      var representative = next.orElse(slots.isEmpty() ? Map.of() : slots.get(0));
      out.add(
          m(
              "doctorId",
              id,
              "name",
              dr.get("name"),
              "scope",
              dr.get("scope"),
              "earliest",
              next.map(x -> x.get("startsAt")).orElse(null),
              "campus",
              representative.get("campusName"),
              "fee",
              representative.get("fee"),
              "note",
              next.isPresent() ? "可预约" : slots.isEmpty() ? "没有符合条件的排班" : "符合条件时段已满"));
    }
    return ok(m("items", out));
  }

  /** 只放宽调用方允许改变的条件，并将变化一项项返给页面。患者确认前不会替换原来的选择。 */
  @GetMapping("/alternatives")
  ResponseEntity<?> alternatives(
      @RequestParam List<String> relax, @RequestParam Map<String, String> p) {
    Set<String> allowed = new LinkedHashSet<>(relax);
    if (allowed.isEmpty() || !Set.of("date", "period", "doctorId").containsAll(allowed))
      throw Problem.bad("relax");
    var orig = s.get(req(p, "slotId", 48));
    if (!st(orig, "departmentId").equals(req(p, "departmentId", 48)))
      throw Problem.bad("departmentId");
    var f = LocalDate.parse(req(p, "from", 10));
    var t = LocalDate.parse(req(p, "to", 10));
    if (t.isBefore(f) || t.isAfter(f.plusDays(366))) throw Problem.bad("from / to");
    var q = new HashMap<>(p);
    String refDoctor = st(p, "doctorId");
    if (refDoctor.isEmpty()) refDoctor = st(orig, "doctorId");
    String refPeriod = st(p, "period");
    if (refPeriod.isEmpty()) refPeriod = st(orig, "period");
    q.put("doctorId", allowed.contains("doctorId") ? "" : refDoctor);
    q.put("period", allowed.contains("period") ? "" : refPeriod);
    if (allowed.contains("date")) {
      var today = d.now().plusHours(8).toLocalDate();
      var earliest = f.minusDays(30).isBefore(today) ? today : f.minusDays(30);
      var end = t.plusDays(30);
      if (end.isAfter(earliest.plusDays(366))) end = earliest.plusDays(366);
      q.put("from", earliest.toString());
      q.put("to", end.toString());
    }
    var items = new ArrayList<Map<String, Object>>();
    var reasons = new ArrayList<Map<String, Object>>();
    for (var x : candidates(q)) {
      if (x.get("slotId").equals(orig.get("slotId"))
          || ((Number) x.get("remaining")).intValue() <= 0) continue;
      var dif = new ArrayList<Map<String, Object>>();
      var day = LocalDate.parse(st(x, "day"));
      if (day.isBefore(f) || day.isAfter(t))
        dif.add(
            m(
                "field",
                "date",
                "before",
                f + " ~ " + t,
                "after",
                day.toString(),
                "reason",
                "需更换日期"));
      if (!refPeriod.equals(x.get("period")))
        dif.add(
            m("field", "period", "before", refPeriod, "after", x.get("period"), "reason", "需更换时段"));
      if (!refDoctor.equals(x.get("doctorId")))
        dif.add(
            m(
                "field",
                "doctorId",
                "before",
                orig.get("doctorName"),
                "after",
                x.get("doctorName"),
                "reason",
                "同科换医"));
      if (dif.isEmpty() && !orig.get("startsAt").equals(x.get("startsAt")))
        dif.add(
            m(
                "field",
                "time",
                "before",
                orig.get("startsAt"),
                "after",
                x.get("startsAt"),
                "reason",
                "原筛选范围内另一时段"));
      items.add(x);
      reasons.add(m("slotId", x.get("slotId"), "changes", dif));
      if (items.size() == 30) break;
    }
    return ok(m("items", items, "reasons", reasons));
  }
}
