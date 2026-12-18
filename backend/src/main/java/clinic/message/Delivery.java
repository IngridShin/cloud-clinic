package clinic.message;

import static clinic.common.Data.*;

import clinic.common.*;
import clinic.schedule.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 后台通知投递器。发件箱是已经发生的业务事件，收件箱才是用户看到的消息，二者不是一张表。 */
@Service
public class Delivery {
  final Data d;
  final Slots s;

  public Delivery(Data d, Slots s) {
    this.d = d;
    this.s = s;
  }

  /** 按批取到期的待投递事件，每个事件单独处理；短暂失败只安排重试，不撤销此前成功的预约。 */
  @Scheduled(fixedDelay = 500)
  public void deliver() {
    for (var x :
        d.db.queryForList(
            "select id from outbox_event where done=false and retry_at<=utc_timestamp(6) order by"
                + " retry_at,id limit 75")) {
      String eid = st(x, "id");
      try {
        d.tx.executeWithoutResult(t -> deliver(eid));
      } catch (RuntimeException ex) {
        d.db.update(
            "update outbox_event set"
                + " attempts=attempts+1,last_error='RETRY_DELIVERY',retry_at=date_add(utc_timestamp(6),interval"
                + " 5 second) where id=? and done=false",
            eid);
      }
    }
  }

  /** 普通预约通知发给操作者和就诊人本人；释放名额则重新检查时段和有效订阅。提醒并不锁号。 */
  void deliver(String eid) {
    var e = d.one("select * from outbox_event where id=? for update", eid);
    if (Boolean.TRUE.equals(e.get("done")) || "1".equals(st(e, "done"))) return;
    String type = st(e, "event_type");
    var recipients = new LinkedHashSet<String>();
    if (type.endsWith("_RELEASE")) {
      var slot = s.get(st(e, "slot_id"));
      if ("ACTIVE".equals(slot.get("departmentStatus"))
          && "OPEN".equals(slot.get("scheduleStatus"))
          && parseTime(st(slot, "startsAt")).isAfter(d.now())
          && ((Number) slot.get("remaining")).intValue() > 0) {
        var rows =
            d.db.queryForList(
                "select distinct su.actor_id from subscription su join patient p on"
                    + " p.id=su.patient_id where su.status='WAITING' and su.created_at<=? and"
                    + " su.expires_at>utc_timestamp(6) and su.department_id=? and (su.doctor_id is"
                    + " null or su.doctor_id=?) and ? between su.day_from and su.day_to and"
                    + " su.period=? and (su.actor_id=p.account_id or exists(select 1 from"
                    + " resolved_grant g join access_grant_scope gs on gs.grant_id=g.id where"
                    + " g.id=su.grant_id and g.patient_id=su.patient_id and g.proxy_id=su.actor_id"
                    + " and g.status='ACTIVE' and g.expires_at>utc_timestamp(6) and"
                    + " gs.scope_code='SUBSCRIBE'))",
                e.get("created_at"),
                slot.get("departmentId"),
                slot.get("doctorId"),
                slot.get("day"),
                slot.get("period"));
        for (var r : rows) recipients.add(st(r, "actor_id"));
      }
    } else {
      recipients.add(st(e, "actor_id"));
      recipients.add(
          st(
              d.one("select account_id from patient where id=?", e.get("patient_id")),
              "account_id"));
    }
    for (String recipient : recipients)
      d.db.update(
          "insert into inbox_message(id,event_id,recipient_id) values(?,?,?) on"
              + " duplicate key update is_read=inbox_message.is_read",
          id("msg"),
          eid,
          recipient);
    d.db.update(
        "update outbox_event set done=true,attempts=attempts+1,last_error=null where id=?", eid);
  }

  /** 把过期或失去有效代办授权的订阅移出等待状态，避免继续接收不应出现的通知。 */
  @Scheduled(fixedDelay = 1500)
  public void reap() {
    d.db.update(
        "update subscription set status='EXPIRED' where status='WAITING' and"
            + " expires_at<=utc_timestamp(6)");
    d.db.update(
        "update subscription su join patient p on p.id=su.patient_id set su.status='WITHDRAWN'"
            + " where su.status='WAITING' and su.actor_id<>p.account_id and not exists(select 1"
            + " from resolved_grant g join access_grant_scope gs on gs.grant_id=g.id where"
            + " g.id=su.grant_id and g.proxy_id=su.actor_id and g.patient_id=su.patient_id and"
            + " g.status='ACTIVE' and g.expires_at>utc_timestamp(6) and"
            + " gs.scope_code='SUBSCRIBE')");
  }
}
