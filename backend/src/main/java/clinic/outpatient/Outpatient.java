package clinic.outpatient;

import static clinic.common.Data.*;

import clinic.common.*;
import clinic.identity.Identity.Actor;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * 六岗门诊的事务入口。预约号定位挂号来源，就诊号串联这一趟门诊，单号只指其中一个执行项目。 Six-role synthetic outpatient workflow. Registry and
 * booking mutations share the original appointment lock; all subsequent mutations serialize on the
 * visit before the individual order. The encounter does not allocate a second slot. A
 * patient/proxy/admin cannot acquire clinical permissions through the appointment grant APIs.
 */
@Service
public class Outpatient {
  final Data d;

  final OrderDetails details;

  public Outpatient(Data d, OrderDetails details) {
    this.details = details;
    this.d = d;
  }

  // 角色名与单据类型不是同一概念：例如药房岗位是 PHARMACY，只能处理 RX 处方单。
  private static final Map<String, String> QUEUE =
      Map.of("EXAM", "EXAM", "LAB", "LAB", "PROCEDURE", "PROCEDURE", "PHARMACY", "RX");
  static final String VISIT =
      " from op_visit v join appointment a on a.id=v.appointment_id join slot sl on sl.id=a.slot_id"
          + " join schedule s on s.id=sl.schedule_id join doctor doc on doc.id=s.doctor_id join"
          + " patient p on p.id=a.patient_id join account u on u.id=p.account_id left join"
          + " op_charge c on c.visit_id=v.id";
  // 状态由数据库记录推导：没有收费凭据是已登记，收费且未写门诊记录是待接诊。
  static final String HEAD =
      "select v.id as visitId,a.id as appointmentId,a.patient_id as patientId,u.masked_name as"
          + " patientName,doc.name as doctorName,v.registration_fee_cents as"
          + " feeCents,v.registered_at as registeredAt,v.registered_by as cashierId,c.id as"
          + " receiptId,c.amount_cents as amountCents,c.recorded_at as paidAt,c.recorded_by as"
          + " chargedBy,v.closed_at as closedAt,case when c.id is null then 'REGISTERED' when"
          + " v.closed_at is not null then 'CLOSED' when v.chart is null then 'WAITING' else"
          + " 'IN_VISIT' end as state";
  static final String ORDERS =
      "select o.id as orderId,o.visit_id as visitId,(select a2.patient_id from op_visit v2 join"
          + " appointment a2 on a2.id=v2.appointment_id where v2.id=o.visit_id) as"
          + " patientId,o.kind,o.title,o.issued_by as issuedBy,o.issued_at as"
          + " issuedAt,f.result_text as result,f.done_by as doneBy,f.done_at as"
          + " doneAt,f.reviewed_by as reviewedBy,f.reviewed_at as reviewedAt,if(f.order_id is"
          + " null,'PENDING','DONE') as state from op_order o left join op_fulfillment f on"
          + " f.order_id=o.id";

  static void role(Actor a, String name) {
    if (!name.equals(a.role())) throw Problem.denied();
  }

  static Problem state(String msg) {
    return Problem.conflict("WORKFLOW_STATE", msg);
  }

  /** 同一就诊的收费、开单、执行、结诊都先锁就诊主记录，避免在不同表同时作出互斥决定。 */
  void lockVisit(String visit) {
    d.one("select id from op_visit where id=? for update", visit);
  }

  static void active(Map<String, Object> row) {
    if (row.get("closedAt") != null) throw state("本次就诊已结束。");
  }

  /** 收费岗只读登记和收费信息；接诊医生须匹配原排班且此就诊已收费，才能看到门诊记录。 */
  Map<String, Object> header(Actor a, String visit) {
    if ("CASHIER".equals(a.role())) return d.one(HEAD + VISIT + " where v.id=?", visit);
    role(a, "DOCTOR");
    return d.one(
        HEAD
            + ",v.chart,v.chart_by as chartBy,v.chart_at as chartAt,v.closed_by as closedBy"
            + VISIT
            + " join op_doctor_account da on da.doctor_id=s.doctor_id and da.account_id=? where"
            + " v.id=? and c.id is not null",
        a.id(),
        visit);
  }

  Map<String, Object> visit(Actor a, String visit) {
    var v = header(a, visit);
    if ("DOCTOR".equals(a.role()))
      v.put(
          "orders",
          d
              .db
              .queryForList(ORDERS + " where o.visit_id=? order by o.issued_at,o.id", visit)
              .stream()
              .map(details::decorate)
              .toList());
    return v;
  }

  // A bounded recent queue plus exact lookup for older records. A doctor sees only assigned slots.
  List<Map<String, Object>> work(Actor a, String term) {
    if (term.length() > 80) throw Problem.bad("query");
    if ("CASHIER".equals(a.role()))
      return d.db.queryForList(
          HEAD + VISIT + " where (?='' or v.id=? or a.id=?) order by v.registered_at desc limit 80",
          term,
          term,
          term);
    if ("DOCTOR".equals(a.role()))
      return d.db.queryForList(
          HEAD
              + VISIT
              + " join op_doctor_account da on da.doctor_id=s.doctor_id and da.account_id=? where"
              + " c.id is not null and (?='' or v.id=? or a.id=? or exists(select 1 from op_order"
              + " oo where oo.visit_id=v.id and oo.id=?)) order by (v.closed_at is null)"
              + " desc,v.registered_at desc limit 80",
          a.id(),
          term,
          term,
          term,
          term);
    String kind = QUEUE.get(a.role());
    if (kind == null) throw Problem.denied();
    return d
        .db
        .queryForList(
            ORDERS
                + " join op_visit v on v.id=o.visit_id join appointment a on a.id=v.appointment_id"
                + " where o.kind=? and (?='' or v.id=? or a.id=? or o.id=?) order by (f.order_id is"
                + " null) desc,o.issued_at desc limit 80",
            kind,
            term,
            term,
            term,
            term)
        .stream()
        .map(details::decorate)
        .toList();
  }

  /** UC07 的只读预览：两项身份匹配后才返回院区、时段及参考费，不建立就诊，不占号。 */
  Map<String, Object> preview(Actor actor, Map<String, Object> body) {
    role(actor, "CASHIER");
    String aid = req(body, "appointmentId", 48), pid = req(body, "patientId", 48);
    var row =
        d.one(
            "select a.id as appointmentId,a.patient_id as patientId,a.status,ca.name as"
                + " campus,doc.name as doctor,sl.starts_at as startsAt,sl.ends_at as"
                + " endsAt,coalesce(v.registration_fee_cents,sl.fee) as feeCents,v.id as visitId"
                + " from appointment a join slot sl on sl.id=a.slot_id join schedule sc on"
                + " sc.id=sl.schedule_id join campus ca on ca.id=sc.campus_id join doctor doc on"
                + " doc.id=sc.doctor_id left join op_visit v on v.appointment_id=a.id where a.id=?",
            aid);
    if (!pid.equals(row.get("patientId")))
      throw Problem.conflict("PATIENT_MISMATCH", "请重新核对预约编号与实际就诊人编号。");
    if (!"ACTIVE".equals(row.get("status"))) throw state("预约已取消或已改约，不得登记。");
    if (row.get("visitId") == null) {
      if (!d.exists(
          "select sl.id from slot sl join appointment a on a.slot_id=sl.id join schedule sc on"
              + " sc.id=sl.schedule_id where a.id=? and sc.local_day>=date(utc_timestamp()+interval"
              + " 8 hour)",
          aid)) throw state("预约日期已过，不得登记。");
      if (d.exists(
          "select id from slot_hold where appointment_id=? and status='PENDING' and"
              + " expires_at>utc_timestamp(6)",
          aid)) throw state("原预约仍有改约暂锁，请先处理。");
    }
    row.put("startsAt", iso(row.get("startsAt")));
    row.put("endsAt", iso(row.get("endsAt")));
    return row;
  }

  /**
   * 从有效预约创建门诊就诊记录（F14）。重复登记只返回同一就诊号；没有第二次占号。
   *
   * @param actor 当前收费岗账号
   * @param body 原预约编号与实际就诊人编号，两者需要匹配
   * @return 已存在或新建的就诊摘要
   */
  Map<String, Object> register(Actor actor, Map<String, Object> body) {
    role(actor, "CASHIER");
    var aid = req(body, "appointmentId", 48);
    var pid = req(body, "patientId", 48);
    return d.tx.execute(
        t -> {
          var a =
              d.one(
                  "select id,patient_id,status,slot_id from appointment where id=? for update",
                  aid);
          if (!pid.equals(a.get("patient_id")))
            throw Problem.conflict("PATIENT_MISMATCH", "请重新核对预约编号与实际就诊人编号。");
          if (!"ACTIVE".equals(a.get("status"))) throw state("预约已取消或已改约，不得登记。");
          // 先识别已经办理的那一笔，再检查新登记的限制；仍有改约暂锁时不能在旧号上办理。
          var prev = d.db.queryForList("select id from op_visit where appointment_id=?", aid);
          if (!prev.isEmpty()) return visit(actor, st(prev.get(0), "id"));
          if (d.exists(
              "select id from slot_hold where appointment_id=? and status='PENDING' and"
                  + " expires_at>utc_timestamp(6)",
              aid)) throw state("原预约仍有改约暂锁；请患者先确认或放弃。");
          if (!d.exists(
              "select sl.id from slot sl join schedule s on s.id=sl.schedule_id where sl.id=? and"
                  + " s.local_day>=date(utc_timestamp()+interval 8 hour)",
              a.get("slot_id"))) throw state("预约日期已过，不得登记。");
          // 再取当前票价，与窗口刚才核对的读数比较；后台目录改变时须重新确认。
          var fee =
              d.db.queryForObject(
                  "select fee from slot where id=? for share", Integer.class, a.get("slot_id"));
          if (body.containsKey("expectedFeeCents")
              && integer(body, "expectedFeeCents", 0, 10000000) != fee)
            throw state("挂号费已变化，请重新核对预约。");
          String v = id("v");
          d.db.update(
              "insert into op_visit(id,appointment_id,registered_by,registration_fee_cents)"
                  + " values(?,?,?,?)",
              v,
              aid,
              actor.id(),
              fee);
          return visit(actor, v);
        });
  }

  /** 模拟收挂号费，只在本库保存凭据，不调用支付。金额取登记时冻结的分值，不信任前端报价。 */
  Map<String, Object> charge(Actor actor, String v) {
    role(actor, "CASHIER");
    return d.tx.execute(
        t -> {
          lockVisit(v);
          if (!d.exists("select id from op_charge where visit_id=?", v)) {
            d.db.update(
                "insert into op_charge(id,visit_id,amount_cents,recorded_by) select"
                    + " ?,id,registration_fee_cents,? from op_visit where id=?",
                id("c"),
                actor.id(),
                v);
          }
          return visit(actor, v);
        });
  }

  /** 医生保存本次虚构门诊记录；第一次保存表示进入接诊中，已结诊则不能继续修改。 */
  Map<String, Object> saveChart(Actor actor, String v, Map<String, Object> b) {
    role(actor, "DOCTOR");
    String note = req(b, "chart", 1000);
    return d.tx.execute(
        t -> {
          lockVisit(v);
          var row = header(actor, v);
          active(row);
          if (!note.equals(row.get("chart")))
            d.db.update(
                "update op_visit set chart=?,chart_by=?,chart_at=utc_timestamp(6) where id=?",
                note,
                actor.id(),
                v);
          return visit(actor, v);
        });
  }

  /** 签发一张单据。重试使用同一 intentKey：相同类型和标题返回原就诊，不同内容不能复用旧键。 */
  Map<String, Object> issue(Actor actor, String v, Map<String, Object> b) {
    role(actor, "DOCTOR");
    String kind = req(b, "kind", 12), title = req(b, "title", 120), key = req(b, "intentKey", 80);
    if (!QUEUE.containsValue(kind)) throw Problem.bad("kind");
    return d.tx.execute(
        t -> {
          lockVisit(v);
          var row = header(actor, v);
          var old =
              d.db.queryForList(
                  "select id,kind,title from op_order where visit_id=? and intent_key=?", v, key);
          if (!old.isEmpty()) {
            if (!kind.equals(old.get(0).get("kind"))
                || !title.equals(old.get(0).get("title"))
                || (kind.equals("RX")
                    && !details.item(b).equals(details.signed(st(old.get(0), "id")))))
              throw state("同一操作编号不得改换项目。");
            return visit(actor, v);
          }
          active(row);
          if (row.get("chart") == null) throw state("请先接诊并保存门诊记录。");
          String oid = id("o");
          var signed = kind.equals("RX") ? details.item(b) : null;
          d.db.update(
              "insert into op_order(id,visit_id,intent_key,kind,title,issued_by)"
                  + " values(?,?,?,?,?,?)",
              oid,
              v,
              key,
              kind,
              title,
              actor.id());
          if (signed != null) details.sign(oid, signed);
          return visit(actor, v);
        });
  }

  /** 只允许原单对应岗位回填；报告与结构化明细必须同时提交。不同的重试内容不能覆盖首次结果。 */
  Map<String, Object> execute(Actor actor, String oid, Map<String, Object> b) {
    String kind = QUEUE.get(actor.role());
    if (kind == null) throw Problem.denied();

    return d.tx.execute(
        t -> {
          // Limit lookup by role before exposing an order, its visit identifier or its result.
          var allowed = d.one("select visit_id from op_order where id=? and kind=?", oid, kind);
          var v = st(allowed, "visit_id");
          lockVisit(v);
          var row = d.one(ORDERS + " where o.id=? and o.kind=?", oid, kind);
          // 对每类执行都重新核对本次就诊及就诊人；服务端从原单查人，不接受其他就诊的结果。
          String pid = req(b, "patientId", 48);
          if (!v.equals(req(b, "visitId", 48)) || !pid.equals(row.get("patientId")))
            throw state("就诊编号或就诊人不符。");
          String result = req(b, "result", 600);
          var values = kind.equals("LAB") ? details.values(b) : null;
          var dispensed = kind.equals("RX") ? details.item(b) : null;
          if (dispensed != null && !dispensed.equals(details.signed(oid)))
            throw state("药品、规格或数量与已签发处方不符，未发药。");
          if (row.get("doneAt") != null) {
            if (values != null && !values.equals(details.savedValues(oid)))
              throw state("已执行，不能改写检验指标。");
            if (!result.equals(row.get("result"))) throw state("已执行；不允许再次登记或覆盖原结果。");
            return details.decorate(row);
          }
          if (d.exists("select id from op_visit where id=? and closed_at is not null", v))
            throw state("本次就诊已结束。");
          d.db.update(
              "insert into op_fulfillment(order_id,result_text,done_by) values(?,?,?)",
              oid,
              result,
              actor.id());
          if (values != null)
            values.forEach(
                (code, value) ->
                    d.db.update("insert into lab_value values(?,?,?)", oid, code, value));
          if (dispensed != null)
            d.db.update(
                "insert into rx_dispensing values(?,?,?,?,?)",
                oid,
                pid,
                dispensed.drug(),
                dispensed.spec(),
                dispensed.quantity());
          return details.decorate(d.one(ORDERS + " where o.id=?", oid));
        });
  }

  /** 医生确认已阅的对象必须是本次就诊的检查或检验结果；“执行岗已提交”不代表“医生已阅”。 */
  Map<String, Object> review(Actor actor, String v, String oid) {
    role(actor, "DOCTOR");
    return d.tx.execute(
        t -> {
          lockVisit(v);
          header(actor, v);
          var row =
              d.one(ORDERS + " where o.id=? and o.visit_id=? and o.kind in ('EXAM','LAB')", oid, v);
          if (row.get("doneAt") == null) throw state("尚无回传结果，不能确认阅览。");
          if (row.get("reviewedAt") == null)
            d.db.update(
                "update op_fulfillment set reviewed_by=?,reviewed_at=utc_timestamp(6) where"
                    + " order_id=?",
                actor.id(),
                oid);
          return visit(actor, v);
        });
  }

  /** 结诊前要求已保存门诊记录、所有已开单已执行、检查检验结果已阅。没有开单的就诊无需硬走四岗。 */
  Map<String, Object> close(Actor actor, String v) {
    role(actor, "DOCTOR");
    return d.tx.execute(
        t -> {
          lockVisit(v);
          var row = header(actor, v);
          if (row.get("closedAt") == null) {
            if (row.get("chart") == null) throw state("请先保存门诊记录。");
            var blocked =
                d.db.queryForList(
                    "select concat(o.id, if(f.order_id is null,'（待执行）','（待阅）')) from op_order o"
                        + " left join op_fulfillment f on f.order_id=o.id where o.visit_id=? and"
                        + " (f.order_id is null or (o.kind in ('EXAM','LAB') and f.reviewed_at is"
                        + " null)) order by o.issued_at,o.id limit 5",
                    String.class,
                    v);
            if (!blocked.isEmpty())
              throw state("仍有未执行的单据或未阅的检查检验结果，请核对：" + String.join("、", blocked));
            d.db.update(
                "update op_visit set closed_at=utc_timestamp(6),closed_by=? where id=?",
                actor.id(),
                v);
          }
          return visit(actor, v);
        });
  }
}
