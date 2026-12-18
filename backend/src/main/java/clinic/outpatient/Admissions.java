package clinic.outpatient;

import static clinic.common.Data.*;
import static clinic.outpatient.Outpatient.*;

import clinic.common.*;
import clinic.identity.Identity.Actor;
import java.util.*;
import org.springframework.stereotype.Service;

/** F20–F22：以门诊就诊为来源，申请和入院各有独立编号；有入院行才代表已入院。 */
@Service
public class Admissions {
  final Data d;
  final Outpatient op;

  Admissions(Data d, Outpatient op) {
    this.d = d;
    this.op = op;
  }

  private static final String Q =
      "select r.id as requestId,r.visit_id as visitId,r.target_dept as targetDept,dep.name as"
          + " targetName,r.reason,r.requested_by as requestedBy,r.requested_at as requestedAt,"
          + " a.patient_id as patientId,s.campus_id as campusId,n.id as admissionId,n.registered_by"
          + " as registeredBy,n.registered_at as registeredAt,if(n.id is null,'PENDING','ADMITTED')"
          + " as state from transfer_request r join department dep on dep.id=r.target_dept join"
          + " op_visit v on v.id=r.visit_id join appointment a on a.id=v.appointment_id join slot"
          + " sl on sl.id=a.slot_id join schedule s on s.id=sl.schedule_id left join admission n on"
          + " n.request_id=r.id ";

  /** 每次重查同一个范围。医生查自己的排班；登记岗查所属院区；患者/代办没有院内权限。 */
  List<Map<String, Object>> list(Actor a, String q) {
    if (q.length() > 48) throw Problem.bad("就诊编号或申请编号");
    String scope =
        switch (a.role()) {
          case "DOCTOR" -> "join op_doctor_account scope on scope.doctor_id=s.doctor_id ";
          case "ADMISSION" -> "join admission_scope scope on scope.campus_id=s.campus_id ";
          default -> throw Problem.denied();
        };
    return d.db.queryForList(
        Q
            + scope
            + "where scope.account_id=? and (?='' or r.visit_id=? or r.id=?) order by (n.id is"
            + " null) desc,r.requested_at desc,r.id limit 80",
        a.id(),
        q,
        q,
        q);
  }

  Map<String, Object> one(Actor a, String q) {
    var found = list(a, q);
    if (found.isEmpty()) throw Problem.missing();
    return found.get(0);
  }

  Map<String, Object> apply(Actor a, String visit, Map<String, Object> b) {
    role(a, "DOCTOR");
    String dept = req(b, "targetDept", 48), reason = req(b, "reason", 240);
    return d.tx.execute(
        t -> {
          // 与结诊共用就诊锁。若请求早已成功，可在结诊后重放取回相同申请，不新建申请。
          op.lockVisit(visit);
          var v = op.header(a, visit);
          var old = list(a, visit);
          if (!old.isEmpty()) {
            var r = old.get(0);
            if (!dept.equals(r.get("targetDept")) || !reason.equals(r.get("reason")))
              throw state("已有不同内容的转住院申请。");
            return r;
          }
          active(v);
          if (v.get("chart") == null) throw state("请先保存本次门诊记录。");
          if (!d.exists("select id from department where id=? and status='ACTIVE' for share", dept))
            throw Problem.bad("拟入科室");
          String id = id("tr");
          d.db.update(
              "insert into transfer_request(id,visit_id,target_dept,reason,requested_by)"
                  + " values(?,?,?,?,?)",
              id,
              visit,
              dept,
              reason,
              a.id());
          return one(a, id);
        });
  }

  Map<String, Object> admit(Actor a, String rid, Map<String, Object> b) {
    role(a, "ADMISSION");
    String pid = req(b, "patientId", 48), dept = req(b, "targetDept", 48);
    return d.tx.execute(
        t -> {
          // 先按当前登记岗院区锁住申请主行：并发办理被串行化，越权请求看不到其他院区的存在性。
          d.one(
              "select r.id from transfer_request r join op_visit v on v.id=r.visit_id join"
                  + " appointment a on a.id=v.appointment_id join slot sl on sl.id=a.slot_id join"
                  + " schedule s on s.id=sl.schedule_id join admission_scope scope on"
                  + " scope.campus_id=s.campus_id where r.id=? and scope.account_id=? for update of"
                  + " r",
              rid,
              a.id());
          var r = one(a, rid);
          if (!pid.equals(r.get("patientId")) || !dept.equals(r.get("targetDept")))
            throw state("就诊人或拟入科室不符，未办理入院。");
          if (r.get("admissionId") == null)
            d.db.update(
                "insert into admission(id,request_id,registered_by) values(?,?,?)",
                id("in"),
                rid,
                a.id());
          return one(a, rid);
        });
  }
}
