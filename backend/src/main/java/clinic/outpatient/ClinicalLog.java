package clinic.outpatient;

import clinic.common.*;
import clinic.identity.Identity.Actor;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/** 业务成功与成功日志同一事务；业务拒绝则先回滚，再独立保存原因码。 */
@Service
public class ClinicalLog {
  final Data d;

  ClinicalLog(Data d) {
    this.d = d;
  }

  <T> T call(Actor actor, String action, String ref, Supplier<T> work) {
    // 非编号型输入不保存，避免把误填的自由文本写进日志。
    String key = ref != null && ref.matches("[A-Za-z0-9_-]{1,80}") ? ref : "UNKNOWN";
    // 内层业务服务复用这个外层事务和就诊/单据锁；同一事务回滚，成功日志也不会保留。
    try {
      return d.tx.execute(
          t -> {
            T value = work.get();
            write(actor, action, key, "SUCCESS", "OK");
            return value;
          });
    } catch (Problem rejected) {
      // 这里原事务已结束。另起一个短事务记录拒绝，否则它也会被业务回滚抹去。
      d.tx.executeWithoutResult(t -> write(actor, action, key, "REJECT", rejected.code));
      throw rejected;
    }
  }

  void write(Actor a, String op, String key, String outcome, String code) {
    d.db.update(
        "insert into clinical_audit(actor_id,actor_role,action_name,ref_id,outcome,result_code)"
            + " values(?,?,?,?,?,?)",
        a.id(),
        a.role(),
        op,
        key,
        outcome,
        code);
  }

  List<Map<String, Object>> find(Actor a, String ref) {
    a.staff();
    if (!ref.matches("[A-Za-z0-9_-]{1,80}")) throw Problem.bad("业务编号");
    return d.db.queryForList(
        "select actor_id as account,actor_role as role,action_name as action,ref_id as"
            + " ref,outcome,result_code as code,created_at as time from clinical_audit where"
            + " ref_id=? or ref_id in (select appointment_id from op_visit where id=? union all"
            + " select id from op_order where visit_id=? union all select id from transfer_request"
            + " where visit_id=?) order by id desc limit 100",
        ref,
        ref,
        ref,
        ref);
  }
}
