package clinic.identity;

import static clinic.common.Data.*;
import static clinic.common.Web.m;

import clinic.common.*;
import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Identity implements ApplicationRunner {
  public static final Set<String> ALL = Set.of("READ", "BOOK", "SUBSCRIBE", "CANCEL", "RESCHEDULE");
  final Data d;
  final String password;
  final BCryptPasswordEncoder enc = new BCryptPasswordEncoder();
  final SecureRandom random = new SecureRandom();

  public Identity(Data d, @Value("${clinic.demo-password}") String password) {
    this.d = d;
    this.password = password;
  }

  public void run(ApplicationArguments args) {
    if (password == null || password.length() < 10) throw new IllegalStateException("演示口令至少10个字符");
    d.tx.executeWithoutResult(
        t -> {
          var existing = d.db.queryForList("select password_hash from account where id='u01'");
          if (!existing.isEmpty()) {
            if (!enc.matches(password, st(existing.get(0), "password_hash"))) {
              String updated = enc.encode(password);
              for (int n = 1; n <= 22; n++) {
                String id = "u" + "%02d".formatted(n);
                d.db.update("update account set password_hash=? where id=?", updated, id);
                d.db.update("delete from login_session where account_id=?", id);
              }
            }
            return;
          }
          String hash = enc.encode(password);
          for (int i = 1; i <= 22; i++) {
            String n = "%02d".formatted(i);
            String role = i == 22 ? "STAFF" : "PATIENT";
            d.db.update(
                "insert into account values(?,?,?,?,?)",
                "u" + n,
                i == 22 ? "staff" : "demo" + n,
                hash,
                role,
                i == 22 ? "演示工作人员" : "就诊人·" + n);
            if (i != 22) d.db.update("insert into patient values(?,?)", "p" + n, "u" + n);
          }
        });
  }

  public record Actor(String id, String role, String patient) {
    public boolean self(String p) {
      return patient != null && patient.equals(p);
    }

    public void staff() {
      if (!"STAFF".equals(role)) throw Problem.denied();
    }

    public void user() {
      if ("STAFF".equals(role)) throw Problem.denied();
    }
  }

  public Actor actor(HttpServletRequest r) {
    String b = r.getHeader("Authorization");
    if (b == null || !b.startsWith("Bearer ") || b.length() > 250)
      throw new Problem(401, "LOGIN_REQUIRED", "请先登录演示账号。");
    var l =
        d.db.queryForList(
            "select a.id,a.role,p.id as pid from login_session s join account a on"
                + " a.id=s.account_id left join patient p on p.account_id=a.id where s.digest=? and"
                + " s.expires_at>utc_timestamp(6)",
            sha(b.substring(7)));
    if (l.isEmpty()) throw new Problem(401, "LOGIN_REQUIRED", "登录已过期，请重新登录。");
    var u = l.get(0);
    return new Actor(st(u, "id"), st(u, "role"), (String) u.get("pid"));
  }

  public Map<String, Object> login(Map<String, Object> b) {
    String username = req(b, "account", 80), pw = req(b, "password", 100);
    var list = d.db.queryForList("select * from account where username=?", username);
    if (list.size() != 1 || !enc.matches(pw, st(list.get(0), "password_hash")))
      throw new Problem(401, "INVALID_LOGIN", "账号或口令错误。");
    var u = list.get(0);
    byte[] raw = new byte[32];
    random.nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    d.db.update(
        "insert into login_session values(?,?,date_add(utc_timestamp(6),interval 8 hour))",
        sha(token),
        u.get("id"));
    return m(
        "token",
        token,
        "role",
        u.get("role"),
        "accountId",
        u.get("id"),
        "name",
        u.get("masked_name"));
  }

  public void logout(HttpServletRequest r) {
    actor(r);
    d.db.update(
        "delete from login_session where digest=?", sha(r.getHeader("Authorization").substring(7)));
  }

  public boolean can(Actor a, String pid, String scope, boolean lock) {
    if (a.self(pid)) return true;
    if (a.patient() == null) return false;
    return d.exists(
        "select live.id from access_grant live join resolved_grant g on g.id=live.id join"
            + " access_grant_scope s on s.grant_id=live.id where g.proxy_id=? and g.patient_id=?"
            + " and live.status='ACTIVE' and live.expires_at>utc_timestamp(6) and s.scope_code=?"
            + (lock ? " for share of live" : ""),
        a.id,
        pid,
        scope);
  }

  public void need(Actor a, String pid, String scope, boolean lock) {
    a.user();
    if (!can(a, pid, scope, lock)) throw Problem.denied();
  }

  public void record(Actor a, Map<String, Object> row, String scope, boolean lock) {
    String p = st(row, "patient_id");
    if (!a.self(p) && !a.id.equals(st(row, "actor_id"))) throw Problem.denied();
    need(a, p, scope, lock);
  }

  public List<Map<String, Object>> patients(Actor a) {
    a.user();
    var rs =
        d.db.queryForList(
            "select p.id as patientId,a.masked_name as name from patient p join account a on"
                + " a.id=p.account_id where p.id=? or exists(select 1 from saved_patient s where"
                + " s.account_id=? and s.patient_id=p.id) order by p.id",
            a.patient,
            a.id);
    var result = new ArrayList<Map<String, Object>>();
    for (var r : rs) {
      String p = st(r, "patientId");
      List<String> sc = ALL.stream().sorted().filter(x -> can(a, p, x, false)).toList();
      if (!sc.isEmpty())
        result.add(m("patientId", p, "name", r.get("name"), "scope", sc, "self", a.self(p)));
    }
    return result;
  }
}
