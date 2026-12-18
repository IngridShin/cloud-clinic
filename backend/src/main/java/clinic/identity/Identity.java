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

/** 识别谁在使用系统，并核对他能否为某位就诊人办理指定事项。临床岗位权限和患者代办权限相互独立。 */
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

  /** 启动时建立虚构账号和医生绑定，口令取自演示配置并以哈希形式保存；这里只为课堂环境准备数据。 */
  public void run(ApplicationArguments args) {
    if (password == null || password.length() < 10) throw new IllegalStateException("演示口令至少10个字符");
    d.tx.executeWithoutResult(
        t -> {
          var existing = d.db.queryForList("select password_hash from account where id='u01'");
          String hash = existing.isEmpty() ? null : st(existing.get(0), "password_hash");
          if (hash == null || !enc.matches(password, hash)) hash = enc.encode(password);
          for (int i = 1; i <= 22; i++) {
            String n = "%02d".formatted(i);
            ensure(
                "u" + n,
                i == 22 ? "staff" : "demo" + n,
                hash,
                i == 22 ? "STAFF" : "PATIENT",
                i == 22 ? "演示工作人员" : "就诊人·" + n);
            if (i != 22 && !d.exists("select id from patient where id=?", "p" + n))
              d.db.update("insert into patient values(?,?)", "p" + n, "u" + n);
          }
          String[][] ops = {
            {"cashier", "CASHIER", "挂号收费岗", ""}, {"doctor", "DOCTOR", "林医生·门诊", "d1"},
            {"doctor2", "DOCTOR", "周医生·门诊", "d2"}, {"doctor3", "DOCTOR", "秦医生·门诊", "d3"},
            {"exam", "EXAM", "检查岗", ""}, {"lab", "LAB", "检验岗", ""},
            {"procedure", "PROCEDURE", "处置岗", ""}, {"pharmacy", "PHARMACY", "药房岗", ""},
            {"admission", "ADMISSION", "东院区入院登记", ""}, {"admission2", "ADMISSION", "西院区入院登记", ""}
          };
          for (String[] o : ops) {
            String aid = "op-" + o[0];
            ensure(aid, o[0], hash, o[1], o[2]);
            if ("ADMISSION".equals(o[1])
                && !d.exists("select account_id from admission_scope where account_id=?", aid))
              d.db.update(
                  "insert into admission_scope values(?,?)",
                  aid,
                  o[0].equals("admission") ? "east" : "west");
            if (!o[3].isEmpty()
                && !d.exists("select account_id from op_doctor_account where account_id=?", aid))
              d.db.update(
                  "insert into op_doctor_account(account_id,doctor_id) values(?,?)", aid, o[3]);
          }
        });
  }

  private void ensure(String id, String account, String hash, String role, String name) {
    var rows = d.db.queryForList("select password_hash from account where id=?", id);
    if (rows.isEmpty())
      d.db.update("insert into account values(?,?,?,?,?)", id, account, hash, role, name);
    else if (!hash.equals(rows.get(0).get("password_hash"))) {
      d.db.update("update account set password_hash=? where id=?", hash, id);
      d.db.update("delete from login_session where account_id=?", id);
    }
  }

  /** 已验证会话中的主体：id 是账号，role 是岗位，patient 是绑定的本人就诊人编号（岗位账号可以没有）。 */
  public record Actor(String id, String role, String patient) {
    public boolean self(String p) {
      return patient != null && patient.equals(p);
    }

    public void staff() {
      if (!"STAFF".equals(role)) throw Problem.denied();
    }

    public void user() {
      if (!"PATIENT".equals(role)) throw Problem.denied();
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

  /** 本人可办理自己的事项；代办需同时满足同一对人、授权未撤销且未到期、该动作在获批范围内。 写业务时可选择给授权加共享锁，使撤权与该次操作按数据库事务顺序生效。 */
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

  /** 查阅或操作历史记录时再核对归属：除本人外，只能办理自己代办且当前仍有权限的记录。 */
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
