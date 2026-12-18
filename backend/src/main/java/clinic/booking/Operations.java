package clinic.booking;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.Identity.Actor;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.stereotype.Service;

/**
 * 预约写操作共用的幂等层。幂等指同一意图重试仍得到原结果，而不是创建第二笔业务。
 * 身份、请求标识、请求内容指纹分别回答：谁发的、是哪次、内容有没有被改。
 */
@Service
public class Operations {
  final Data d;
  final clinic.identity.Identity identity;

  public Operations(Data d, clinic.identity.Identity identity) {
    this.d = d;
    this.identity = identity;
  }

  /** 递归排序对象的键再计算指纹；字段排列不同的 JSON 对象不应被当成两种预约请求。 */
  static Object norm(Object v) {
    if (v instanceof Map<?, ?> m) {
      var r = new TreeMap<String, Object>();
      m.forEach((k, x) -> r.put(k.toString(), norm(x)));
      return r;
    }
    if (v instanceof List<?> l) return l.stream().map(Operations::norm).toList();
    return v;
  }

  public ResponseEntity<?> execute(
      Actor a,
      String key,
      String action,
      Map<String, Object> args,
      int success,
      Supplier<Map<String, Object>> work) {
    return execute(a, key, action, args, success, work, () -> {});
  }

  /**
   * 登记操作并在事务中执行业务；如果已有终态则回放，不再调用 work。
   *
   * @param a 当前登录的操作者
   * @param key 客户端为同一业务意图产生并在重试时复用的标识
   * @param action 参与计算请求指纹的动作路径
   * @param args 参与计算指纹的业务参数
   * @param success 成功时的 HTTP 状态码
   * @param work 需要与成功回执一同提交的业务操作
   * @param failed 明确失败时需要执行的清理，如回收改约暂锁
   * @return 首次执行或回放得到的 HTTP 回执
   */
  public ResponseEntity<?> execute(
      Actor a,
      String key,
      String action,
      Map<String, Object> args,
      int success,
      Supplier<Map<String, Object>> work,
      Runnable failed) {
    if (key == null || !key.matches("[a-zA-Z0-9_-]{1,80}")) throw Problem.bad("Idempotency-Key");
    String kind =
        action.endsWith("/confirm")
            ? "CONFIRM"
            : action.endsWith("/cancel") ? "CANCEL" : action.endsWith("/holds") ? "HOLD" : "BOOK";
    String hash = sha(action + "|" + d.encode(norm(args)));
    try {
      d.tx.executeWithoutResult(
          t ->
              d.db.update(
                  "insert into operation_log(actor_id,op_key,fingerprint,op_kind,status)"
                      + " values(?,?,?,?,'PROCESSING')",
                  a.id(),
                  key,
                  hash,
                  kind));
    } catch (DuplicateKeyException ignored) {
    }
    try {
      return d.tx.execute(
          t -> {
            var r = lock(a, key, hash);
            if (!"PROCESSING".equals(r.get("status"))) return replay(a, r);
            var val = work.get();
            save(a, key, "SUCCEEDED", success, "OK", val);
            return reply(success, "OK", val);
          });
    } catch (org.springframework.dao.DataIntegrityViolationException integrity) {
      return fail(
          a, key, hash, new Problem(409, "WRITE_REJECTED", "数据库拒绝此次写入，原操作未生效；请核对后再试。"), failed);
    } catch (Problem e) {
      return fail(a, key, hash, e, failed);
    }
  }

  /** 用独立事务登记已知失败；之前的业务事务已经回滚，旧的成功回执不能被失败覆盖。 */
  ResponseEntity<?> fail(Actor a, String key, String hash, Problem e, Runnable failed) {
    if (e.code.equals("KEY_CONFLICT")) throw e;
    return d.tx.execute(
        t -> {
          var r = lock(a, key, hash);
          if (!"PROCESSING".equals(r.get("status"))) return replay(a, r);
          failed.run();
          var val = m("message", e.getMessage());
          save(a, key, "FAILED", e.status, e.code, val);
          return reply(e.status, e.code, val);
        });
  }

  Map<String, Object> lock(Actor a, String k, String h) {
    var r =
        d.one("select * from operation_log where actor_id=? and op_key=? for update", a.id(), k);
    if (!h.equals(r.get("fingerprint")))
      throw Problem.conflict("KEY_CONFLICT", "此键已用于另一请求；请核对原操作。");
    return r;
  }

  void save(Actor a, String k, String status, int http, String code, Map<String, Object> val) {
    d.db.update(
        "update operation_log set status=?,http_status=?,result_json=? where actor_id=? and"
            + " op_key=?",
        status,
        http,
        d.encode(m("code", code, "data", val)),
        a.id(),
        k);
  }

  /** 即使是回放成功回执，也要检查现在是否仍有权访问。缓存的旧结果不是永久的代办权限。 */
  void checkResult(Actor a, Map<String, Object> r, Map<String, Object> doc) {
    if (!"SUCCEEDED".equals(r.get("status")) || !(doc.get("data") instanceof Map<?, ?> val)) return;
    String kind = st(r, "op_kind");
    Object aid = val.get("oldId");
    if (aid == null) aid = val.get("appointmentId");
    if (aid == null && val.get("holdId") != null)
      aid =
          d.one("select appointment_id from slot_hold where id=?", val.get("holdId"))
              .get("appointment_id");
    if (aid != null) {
      var rec = d.one("select patient_id,actor_id from appointment where id=?", aid);
      String scope = kind.equals("BOOK") ? "BOOK" : kind.equals("CANCEL") ? "CANCEL" : "RESCHEDULE";
      identity.record(a, rec, scope, false);
      if (scope.equals("RESCHEDULE")) identity.record(a, rec, "READ", false);
    }
  }

  ResponseEntity<?> replay(Actor a, Map<String, Object> r) {
    var doc = d.decode(st(r, "result_json"));
    checkResult(a, r, doc);
    return reply(((Number) r.get("http_status")).intValue(), st(doc, "code"), doc.get("data"));
  }

  public Map<String, Object> get(Actor a, String k) {
    var r =
        d.one(
            "select status,op_kind,result_json from operation_log where actor_id=? and op_key=?",
            a.id(),
            k);
    var out = m("status", r.get("status"));
    if (r.get("result_json") != null) {
      var v = d.decode(st(r, "result_json"));
      checkResult(a, r, v);
      out.put("result", v.get("data"));
      out.put("errorCode", "FAILED".equals(r.get("status")) ? v.get("code") : null);
      if (v.get("data") instanceof Map<?, ?> x) {
        for (String f : List.of("appointmentId", "holdId", "oldId", "newId"))
          if (x.containsKey(f)) {
            out.put(f, x.get(f));
            if (!f.equals("oldId")) out.put("resultId", x.get(f));
          }
      }
    }
    return out;
  }
}
