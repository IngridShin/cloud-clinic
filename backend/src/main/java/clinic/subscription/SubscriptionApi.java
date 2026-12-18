package clinic.subscription;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 候补是“有余号时提醒”，不是排队占号。订阅绑定实际就诊人、订阅者、条件和截止日期。 */
@RestController
@RequestMapping("/api/v1/subscriptions")
public class SubscriptionApi {
  final Identity i;
  final Data d;

  public SubscriptionApi(Identity i, Data d) {
    this.i = i;
    this.d = d;
  }

  /** 检查本人或代办订阅权限再保存。若该就诊人已有匹配的有效预约，直接把订阅标为已满足。 */
  @PostMapping
  ResponseEntity<?> create(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return reply(
        201,
        "OK",
        d.tx.execute(
            t -> {
              String p = req(b, "patientId", 48),
                  dep = req(b, "departmentId", 48),
                  doc = st(b, "doctorId"),
                  period = req(b, "period", 5);
              i.need(a, p, "SUBSCRIBE", true);
              if (!Set.of("AM", "PM").contains(period)) throw Problem.bad("period");
              var f = LocalDate.parse(req(b, "from", 10));
              var to = LocalDate.parse(req(b, "to", 10));
              var exp = to.plusDays(1).atStartOfDay().minusHours(8);
              if (f.isAfter(to) || !exp.isAfter(d.now()) || to.isAfter(f.plusDays(366)))
                throw Problem.bad("from / to");
              if (!d.exists(
                  "select id from department where id=? and status='ACTIVE' for share", dep))
                throw Problem.bad("departmentId");
              if (!doc.isBlank()
                  && !d.exists("select id from doctor where id=? and department_id=?", doc, dep))
                throw Problem.bad("doctorId");
              String grant =
                  a.self(p)
                      ? null
                      : st(
                          d.one(
                              "select live.id from access_grant live join resolved_grant g on"
                                  + " g.id=live.id join access_grant_scope gs on"
                                  + " gs.grant_id=live.id where g.patient_id=? and g.proxy_id=? and"
                                  + " live.status='ACTIVE' and live.expires_at>utc_timestamp(6) and"
                                  + " gs.scope_code='SUBSCRIBE' order by g.expires_at desc,g.id"
                                  + " limit 1 for share of live",
                              p,
                              a.id()),
                          "id");
              String id = id("sub");
              d.db.update(
                  "insert into"
                      + " subscription(id,actor_id,patient_id,department_id,doctor_id,day_from,day_to,period,status,grant_id)"
                      + " values(?,?,?,?,?,?,?,?,'WAITING',?)",
                  id,
                  a.id(),
                  p,
                  dep,
                  doc.isBlank() ? null : doc,
                  f,
                  to,
                  period,
                  grant);
              if (d.exists(
                  "select a.id from appointment a join slot s on s.id=a.slot_id join schedule sc on"
                      + " sc.id=s.schedule_id join doctor dr on dr.id=sc.doctor_id where"
                      + " a.patient_id=? and a.status='ACTIVE' and dr.department_id=? and (?='' or"
                      + " dr.id=?) and sc.local_day between ? and ? and"
                      + " if(time(s.starts_at+interval 8 hour)<'12:00:00','AM','PM')=?",
                  p,
                  dep,
                  doc,
                  doc,
                  f,
                  to,
                  period)) d.db.update("update subscription set status='SATISFIED' where id=?", id);
              var saved = d.one("select status,expires_at from subscription where id=?", id);
              return m(
                  "subscriptionId",
                  id,
                  "expiresAt",
                  iso(saved.get("expires_at")),
                  "status",
                  saved.get("status"));
            }));
  }

  @GetMapping
  ResponseEntity<?> list(HttpServletRequest r, @RequestParam String patientId) {
    var a = i.actor(r);
    i.need(a, patientId, "SUBSCRIBE", false);
    var xs =
        d.db.queryForList(
            "select id as subscriptionId,patient_id as patientId,department_id as"
                + " departmentId,doctor_id as doctorId,day_from as dayFrom,day_to as"
                + " dayTo,period,status,expires_at as expiresAt from subscription where"
                + " patient_id=? and (? or actor_id=?) order by id",
            patientId,
            a.self(patientId),
            a.id());
    for (var x : xs) x.put("expiresAt", iso(x.get("expiresAt")));
    return ok(m("items", xs));
  }

  @DeleteMapping("/{id}")
  ResponseEntity<?> leave(HttpServletRequest r, @PathVariable String id) {
    var a = i.actor(r);
    return ok(
        d.tx.execute(
            t -> {
              var sub = d.one("select * from subscription where id=?", id);
              i.record(a, sub, "SUBSCRIBE", true);
              d.db.update(
                  "update subscription set status='WITHDRAWN' where id=? and status='WAITING'", id);
              return m(
                  "subscriptionId",
                  id,
                  "status",
                  d.one("select status from subscription where id=?", id).get("status"));
            }));
  }
}
