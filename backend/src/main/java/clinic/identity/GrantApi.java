package clinic.identity;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 区分“请求代办”和“已经获准”。保存常用就诊人只便于下次选择，不会授予新的操作权限。 */
@RestController
@RequestMapping("/api/v1")
public class GrantApi {
  final Identity i;
  final Data d;

  public GrantApi(Identity i, Data d) {
    this.i = i;
    this.d = d;
  }

  List<String> scopes(Map<String, Object> b) {
    var sc = strings(b, "scope", 5);
    if (!Identity.ALL.containsAll(sc)) throw Problem.bad("scope");
    return sc;
  }

  List<String> requestedScopes(String requestId) {
    return d.db.queryForList(
        "select scope_code from grant_request_scope where request_id=? order by scope_code",
        String.class,
        requestId);
  }

  List<String> effectiveScopes(String grantId) {
    return d.db.queryForList(
        "select scope_code from access_grant_scope where grant_id=? order by scope_code",
        String.class,
        grantId);
  }

  LocalDateTime expiry(Map<String, Object> b) {
    var e = parseTime(req(b, "expiresAt", 50));
    if (!e.isAfter(d.now())) throw Problem.bad("expiresAt（必须未来）");
    return e;
  }

  /** 代办人提交期望的范围与期限，此时只新增待审批申请，不创建有效授权。 */
  @PostMapping("/grant-requests")
  ResponseEntity<?> request(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.user();
    String p = req(b, "patientId", 48);
    if (a.self(p) || !d.exists("select id from patient where id=?", p))
      throw Problem.bad("patientId");
    var sc = scopes(b);
    var e = expiry(b);
    String id = id("req");
    d.tx.executeWithoutResult(
        t -> {
          d.db.update(
              "insert into grant_request(id,proxy_id,patient_id,expires_at) values(?,?,?,?)",
              id,
              a.id(),
              p,
              e);
          for (String scope : sc)
            d.db.update(
                "insert into grant_request_scope(request_id,scope_code) values(?,?)", id, scope);
        });
    return reply(201, "OK", m("applicationId", id, "status", "PENDING"));
  }

  @GetMapping("/grant-requests")
  ResponseEntity<?> pending(
      HttpServletRequest r, @RequestParam(defaultValue = "PENDING") String status) {
    var a = i.actor(r);
    a.user();
    if (!"PENDING".equals(status)) throw Problem.bad("status");
    var rs =
        d.db.queryForList(
            "select g.id as applicationId,a.masked_name as applicant,g.expires_at from"
                + " grant_request g join account a on a.id=g.proxy_id where g.patient_id=? and"
                + " g.status='PENDING' and g.expires_at>utc_timestamp(6) order by g.expires_at",
            a.patient());
    return ok(
        m(
            "items",
            rs.stream()
                .map(
                    x ->
                        m(
                            "applicationId",
                            x.get("applicationId"),
                            "applicant",
                            x.get("applicant"),
                            "scope",
                            requestedScopes(st(x, "applicationId")),
                            "expiresAt",
                            iso(x.get("expires_at"))))
                .toList()));
  }

  /** 本人可以按申请审批或直接授权；基于申请时，批准范围必须是原范围的子集，期限不能延长。 */
  @PostMapping("/grants")
  ResponseEntity<?> approve(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.user();
    return ok(
        d.tx.execute(
            t -> {
              String q = st(b, "applicationId"), proxy = st(b, "proxyId");
              Map<String, Object> g = null;
              if (!q.isEmpty()) {
                g = d.one("select * from grant_request where id=? for update", q);
                if (!a.self(st(g, "patient_id"))) throw Problem.denied();
                if (!proxy.isBlank() && !proxy.equals(g.get("proxy_id")))
                  throw Problem.bad("proxyId");
                proxy = st(g, "proxy_id");
                if ("APPROVED".equals(g.get("status")))
                  return grantResult(d.one("select * from resolved_grant where request_id=?", q));
              }
              var sc = scopes(b);
              var e = expiry(b);
              if (g != null
                  && (!stamp(g.get("expires_at")).isAfter(d.now())
                      || e.isAfter(stamp(g.get("expires_at")))
                      || !requestedScopes(q).containsAll(sc))) throw Problem.bad("授权范围或期限超过申请");
              if (proxy.equals(a.id())
                  || !d.exists("select id from account where id=? and role='PATIENT'", proxy))
                throw Problem.bad("proxyId");
              String gid = id("g");
              d.db.update(
                  "insert into"
                      + " access_grant(id,request_id,direct_proxy_id,direct_patient_id,expires_at,status)"
                      + " values(?,?,?,?,?,'ACTIVE')",
                  gid,
                  q.isEmpty() ? null : q,
                  q.isEmpty() ? proxy : null,
                  q.isEmpty() ? a.patient() : null,
                  e);
              for (String scope : sc)
                d.db.update(
                    "insert into access_grant_scope(grant_id,scope_code) values(?,?)", gid, scope);
              if (!q.isEmpty())
                d.db.update("update grant_request set status='APPROVED' where id=?", q);
              return m("grantId", gid, "scope", sc, "status", "ACTIVE");
            }));
  }

  Map<String, Object> grantResult(Map<String, Object> x) {
    return m(
        "grantId",
        x.get("id"),
        "proxyId",
        x.get("proxy_id"),
        "patientId",
        x.get("patient_id"),
        "scope",
        effectiveScopes(st(x, "id")),
        "expiresAt",
        iso(x.get("expires_at")),
        "status",
        "ACTIVE".equals(x.get("status")) && !stamp(x.get("expires_at")).isAfter(d.now())
            ? "EXPIRED"
            : x.get("status"));
  }

  @GetMapping("/grants")
  ResponseEntity<?> grants(HttpServletRequest r) {
    var a = i.actor(r);
    a.user();
    return ok(
        m(
            "items",
            d
                .db
                .queryForList(
                    "select * from resolved_grant where proxy_id=? or patient_id=? order by id",
                    a.id(),
                    a.patient())
                .stream()
                .map(this::grantResult)
                .toList()));
  }

  /** 撤销授权时一并停止依赖该授权的等待中订阅，防止撤销后仍向代办人发送新的余号提醒。 */
  @DeleteMapping("/grants/{id}")
  ResponseEntity<?> revoke(HttpServletRequest r, @PathVariable String id) {
    var a = i.actor(r);
    return ok(
        d.tx.execute(
            t -> {
              d.one("select id from access_grant where id=? for update", id);
              var g = d.one("select * from resolved_grant where id=?", id);
              if (!a.self(st(g, "patient_id"))) throw Problem.denied();
              d.db.update("update access_grant set status='REVOKED' where id=?", id);
              d.db.update(
                  "update subscription set status='WITHDRAWN' where grant_id=? and"
                      + " status='WAITING'",
                  id);
              return m("grantId", id, "status", "REVOKED");
            }));
  }

  @PostMapping("/patients")
  ResponseEntity<?> save(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.user();
    return ok(
        d.tx.execute(
            t -> {
              String gid = req(b, "grantId", 48);
              d.one("select id from access_grant where id=? for share", gid);
              var g = d.one("select * from resolved_grant where id=?", gid);
              if (!a.id().equals(g.get("proxy_id"))
                  || !"ACTIVE".equals(g.get("status"))
                  || !stamp(g.get("expires_at")).isAfter(d.now())) throw Problem.denied();
              d.db.update(
                  "insert into saved_patient values(?,?) on duplicate key update"
                      + " patient_id=saved_patient.patient_id",
                  a.id(),
                  g.get("patient_id"));
              return m("patientId", g.get("patient_id"));
            }));
  }
}
