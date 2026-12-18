package clinic.outpatient;

import clinic.common.*;
import clinic.identity.Identity.Actor;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** A25：先按就诊单独汇总收费与执行。把收费直接连到四张单再求和会把挂号费算四遍。 */
@Service
public class Reconciliation {
  final Data d;

  Reconciliation(Data d) {
    this.d = d;
  }

  Map<String, Object> daily(Actor a, String campus, LocalDate day) {
    if (!"CASHIER".equals(a.role()) && !"STAFF".equals(a.role())) throw Problem.denied();
    if (!d.exists("select id from campus where id=?", campus)) throw Problem.bad("院区");
    // 按登记日而不是排班日。数据库存 UTC；以北京时间当日零点左闭、次日零点右开取数。
    var from = day.atStartOfDay().minusHours(8);
    var to = from.plusDays(1);
    var row =
        d.one(
            "select count(*) as visits,count(c.id) as receipts,coalesce(sum(c.amount_cents),0) as"
                + " amountCents,coalesce(sum((select count(*) from op_order o join op_fulfillment f"
                + " on f.order_id=o.id where o.visit_id=v.id)),0) as completedOrders from op_visit"
                + " v join appointment a on a.id=v.appointment_id join slot sl on sl.id=a.slot_id"
                + " join schedule s on s.id=sl.schedule_id left join op_charge c on c.visit_id=v.id"
                + " where s.campus_id=? and v.registered_at>=? and v.registered_at<?",
            campus,
            from,
            to);
    return row;
  }
}
