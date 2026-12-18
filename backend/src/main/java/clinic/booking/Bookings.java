package clinic.booking;

import static clinic.common.Data.*;
import static clinic.common.Web.m;

import clinic.booking.dao.AppointmentStore;
import clinic.booking.dto.BookCommand;
import clinic.booking.entity.AppointmentStatus;
import clinic.common.*;
import clinic.identity.*;
import clinic.identity.Identity.Actor;
import clinic.schedule.Slots;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * 预约业务层。patient 是实际就诊人，actor 是操作者；家属代办时两者不同。
 * 新增、退号在调用方开启的事务中进行，写入预约和对应通知事件一起提交。
 */
@Service
public class Bookings {
  final Data d;
  final Identity identity;
  final Slots s;
  final AppointmentStore store;

  public Bookings(Data d, Identity identity, Slots s, AppointmentStore store) {
    this.d = d;
    this.identity = identity;
    this.s = s;
    this.store = store;
  }

  public Map<String, Object> row(String id, boolean lock) {
    return store.find(id, lock);
  }

  /** 先把发生过的事实记进发件箱；通知任务随后投递，消息暂时失败不需要撤销已成功的预约。 */
  void event(String kind, String ref, String slot, String actor, String patient) {
    d.db.update(
        "insert into outbox_event(id,event_type,ref_id,slot_id,actor_id,patient_id)"
            + " values(?,?,?,?,?,?)",
        id("e"),
        kind,
        ref,
        slot,
        actor,
        patient);
  }

  void assertNew(String p, String slot) {
    if (d.exists(
        "select id from appointment where patient_id=? and slot_id=? and status='ACTIVE'", p, slot))
      throw Problem.conflict("DUPLICATE", "该就诊人已约此时段。");
  }

  /**
   * 按时段创建一笔有效预约（F08）。必须先核对代办权限，再加锁并读取最新余号。
   *
   * @param a 由登录会话识别的操作者，不从请求体信任身份
   * @param b 请求中的就诊人编号与时段编号
   * @return 新预约的编号、状态及报到信息
   */
  public Map<String, Object> book(Actor a, Map<String, Object> b) {
    var cmd = BookCommand.read(b);
    String patient = cmd.patientId(), slot = cmd.slotId();
    identity.need(a, patient, "BOOK", true);
    s.departmentLock(slot);
    s.lock(slot);
    var info = s.get(slot);
    s.open(info);
    assertNew(patient, slot);
    s.free(info);
    String aid = id("a");
    store.insertActive(aid, patient, a.id(), slot, null);
    event("BOOKED", aid, slot, a.id(), patient);
    satisfy(patient, info);
    return m(
        "appointmentId",
        aid,
        "status",
        "ACTIVE",
        "patientId",
        patient,
        "guide",
        info.get("guide"),
        "campusName",
        info.get("campusName"));
  }

  /** 只结束实际就诊人名下、且条件匹配的候补。例如甲约到号，乙订阅同一时段仍需继续等。 */
  void satisfy(String p, Map<String, Object> x) {
    d.db.update(
        "update subscription set status='SATISFIED' where patient_id=? and status='WAITING' and"
            + " expires_at>utc_timestamp(6) and department_id=? and (doctor_id is null or"
            + " doctor_id=?) and ? between day_from and day_to and period=?",
        p,
        x.get("departmentId"),
        x.get("doctorId"),
        x.get("day"),
        x.get("period"));
  }

  /** 详情同时返回最新报到指引和有权操作的暂锁；能查看原预约不等于有权替建锁人确认改约。 */
  public Map<String, Object> detail(Actor a, String id) {
    var r = row(id, false);
    identity.record(a, r, "READ", false);
    var slot = s.get(st(r, "slot_id"));
    var out =
        m(
            "appointmentId",
            id,
            "patientId",
            r.get("patient_id"),
            "slotId",
            r.get("slot_id"),
            "status",
            r.get("status"),
            "sourceId",
            r.get("source_id"),
            "guide",
            slot.get("guide"),
            "cancelCutoff",
            slot.get("cancelCutoff"),
            "rescheduleCutoff",
            slot.get("rescheduleCutoff"),
            "slot",
            slot,
            "checkedIn",
            d.exists("select id from op_visit where appointment_id=?", id),
            "activeHold",
            null);
    var hs =
        d.db.queryForList(
            "select * from slot_hold where appointment_id=? and status='PENDING' and"
                + " expires_at>utc_timestamp(6)",
            id);
    if (!hs.isEmpty()) {
      var h = hs.get(0);
      boolean holder = a.id().equals(h.get("actor_id"));
      if (a.self(st(r, "patient_id"))
          || (holder && identity.can(a, st(r, "patient_id"), "RESCHEDULE", false)))
        out.put(
            "activeHold",
            m(
                "holdId",
                h.get("id"),
                "targetSlotId",
                h.get("target_slot_id"),
                "expiresAt",
                iso(h.get("expires_at")),
                "serverTime",
                iso(d.now()),
                "allowedActions",
                holder ? List.of("CONFIRM", "ABANDON") : List.of("ABANDON")));
    }
    return out;
  }

  public List<Map<String, Object>> list(Actor a, String p, String status) {
    identity.need(a, p, "READ", false);
    return d.db.queryForList(
        "select id as appointmentId,patient_id as patientId,slot_id as slotId,status,source_id as"
            + " sourceId from appointment where patient_id=? and (? or actor_id=?) and (?='' or"
            + " status=?) order by created_at desc,id desc",
        p,
        a.self(p),
        a.id(),
        status,
        status);
  }

  // 先锁原预约，再检查是否已登记；否则退号与窗口登记可能同时读到旧状态、都以为自己能办理。
  // Caller has the appointment row lock. Check-in takes the very same lock.
  public void mustBeBeforeArrival(String appointment) {
    if (d.exists("select id from op_visit where appointment_id=?", appointment))
      throw Problem.conflict("ALREADY_CHECKED_IN", "已到院登记，不能在线退号或改约。");
  }

  /** 退号改变原记录状态。业务通知和可用名额释放是不同事件，已经退掉的预约不应再发一次。 */
  public Map<String, Object> cancel(Actor a, String id) {
    var x = row(id, false);
    identity.record(a, x, "CANCEL", true);
    var r = row(id, true);
    mustBeBeforeArrival(id);
    String slot = st(r, "slot_id");
    s.lock(slot);
    String status = st(r, "status");
    if (status.equals("CANCELLED")) return m("appointmentId", id, "status", "CANCELLED");
    if (!status.equals("ACTIVE")) throw Problem.conflict("NOT_ACTIVE", "原预约已改约，不能退旧号。");
    var info = s.get(slot);
    if (!parseTime(st(info, "cancelCutoff")).isAfter(d.now()))
      throw Problem.conflict("CANCEL_CUTOFF", "已过退号截止；报到咨询：" + info.get("guide"));
    if (d.exists(
        "select id from slot_hold where appointment_id=? and status='PENDING' and"
            + " expires_at>utc_timestamp(6)",
        id)) throw Problem.conflict("HOLD_ACTIVE", "请先在预约详情放弃当前暂锁，再单独退号。");
    store.finish(id, AppointmentStatus.CANCELLED);
    event("CANCELLED", id, slot, a.id(), st(r, "patient_id"));
    event("CANCEL_RELEASE", id, slot, null, null);
    return m("appointmentId", id, "status", "CANCELLED");
  }
}
