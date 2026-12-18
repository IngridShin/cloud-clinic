package clinic.booking;

import static clinic.common.Data.*;
import static clinic.common.Web.m;

import clinic.common.*;
import clinic.identity.*;
import clinic.identity.Identity.Actor;
import clinic.schedule.Slots;
import java.time.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 协调旧预约和新时段。暂锁只预留新名额，原预约在确认成功前一直有效。
 * 读代码时区分三个编号：原预约 appointmentId、目标时段 targetSlotId、暂锁 holdId。
 */
@Service
public class Holds {
  final Data d;
  final Identity i;
  final Bookings b;
  final Slots s;

  public Holds(Data d, Identity i, Bookings b, Slots s) {
    this.d = d;
    this.i = i;
    this.b = b;
    this.s = s;
  }

  Map<String, Object> h(String id, boolean lock) {
    return d.one("select * from slot_hold where id=?" + (lock ? " for update" : ""), id);
  }

  void validOld(Map<String, Object> r, Map<String, Object> old) {
    if (!"ACTIVE".equals(r.get("status"))) throw Problem.conflict("NOT_ACTIVE", "原预约不再有效。");
    if (!parseTime(st(old, "rescheduleCutoff")).isAfter(d.now()))
      throw Problem.conflict("RESCHEDULE_CUTOFF", "已过改约截止；咨询：" + old.get("guide"));
  }

  /** 仅把仍为 PENDING 的锁改为终态；只有真正改动一行时才生成释放事件，避免重复通知候补。 */
  void release(Map<String, Object> x, String state) {
    if (d.db.update(
            "update slot_hold set status=? where id=? and status='PENDING'", state, x.get("id"))
        == 1) b.event("HOLD_RELEASE", st(x, "id"), st(x, "target_slot_id"), null, null);
  }

  List<Map<String, Object>> changes(Map<String, Object> old, Map<String, Object> target) {
    var out = new ArrayList<Map<String, Object>>();
    for (String f : List.of("doctorName", "startsAt", "endsAt", "fee", "campusName", "guide"))
      if (!Objects.equals(old.get(f), target.get(f)))
        out.add(m("field", f, "before", old.get(f), "after", target.get(f)));
    return out;
  }

  /** 建立暂锁：锁住原预约并校验改约授权与新时段，再短暂占用目标名额。此时不生成新预约。 */
  public Map<String, Object> create(Actor a, Map<String, Object> x) {
    String aid = req(x, "appointmentId", 48), target = req(x, "targetSlotId", 48);
    var ri = b.row(aid, false);
    i.record(a, ri, "READ", true);
    i.record(a, ri, "RESCHEDULE", true);
    var r = b.row(aid, true);
    b.mustBeBeforeArrival(aid);
    String original = st(r, "slot_id");
    if (original.equals(target)) throw Problem.bad("targetSlotId（不能是原时段）");
    var existing =
        d.db.queryForList(
            "select * from slot_hold where appointment_id=? and status='PENDING' for update", aid);
    if (!existing.isEmpty() && stamp(existing.get(0).get("expires_at")).isAfter(d.now()))
      throw Problem.conflict("HOLD_ACTIVE", "已有暂锁；请打开原预约查看。");
    s.departmentLock(target);
    var ids = new ArrayList<>(List.of(original, target));
    if (!existing.isEmpty()) ids.add(st(existing.get(0), "target_slot_id"));
    s.lock(ids.toArray(String[]::new));
    if (!existing.isEmpty()) release(existing.get(0), "EXPIRED");
    var old = s.get(original);
    validOld(r, old);
    var choice = s.get(target);
    s.free(choice);
    b.assertNew(st(r, "patient_id"), target);
    var now = d.now();
    // 暂锁上限是 120 秒；若原号更早截止或新时段更早开始，必须取其中最早的一刻。
    var expiry =
        List.of(
                now.plusSeconds(120),
                parseTime(st(old, "rescheduleCutoff")),
                parseTime(st(choice, "startsAt")))
            .stream()
            .min(Comparator.naturalOrder())
            .get();
    if (!expiry.isAfter(now)) throw new Problem(410, "HOLD_EXPIRED", "已超出可暂锁时间。");
    String id = id("h");
    d.db.update(
        "insert into slot_hold(id,appointment_id,actor_id,target_slot_id,expires_at,status)"
            + " values(?,?,?,?,?,'PENDING')",
        id,
        aid,
        a.id(),
        target,
        expiry);
    return m(
        "holdId",
        id,
        "status",
        "PENDING",
        "targetSlotId",
        target,
        "expiresAt",
        iso(expiry),
        "serverTime",
        iso(now),
        "changes",
        changes(old, choice));
  }

  /** 返回暂锁状态和本账号可用动作。持有人能确认；本人查看代办人建立的锁时只能放弃。 */
  public Map<String, Object> view(Actor a, String id) {
    var h = h(id, false);
    var r = b.row(st(h, "appointment_id"), false);
    boolean own = a.self(st(r, "patient_id")), creator = a.id().equals(h.get("actor_id"));
    if (!own && !creator) throw Problem.denied();
    if (!own) {
      i.record(a, r, "READ", false);
      i.record(a, r, "RESCHEDULE", false);
    }
    var now = d.now();
    String state = st(h, "status");
    if (state.equals("PENDING") && !stamp(h.get("expires_at")).isAfter(now)) state = "EXPIRED";
    return m(
        "holdId",
        id,
        "appointmentId",
        r.get("id"),
        "status",
        state,
        "targetSlotId",
        h.get("target_slot_id"),
        "serverTime",
        iso(now),
        "expiresAt",
        iso(h.get("expires_at")),
        "allowedActions",
        !state.equals("PENDING")
            ? List.of()
            : creator ? List.of("CONFIRM", "ABANDON") : List.of("ABANDON"),
        "changes",
        changes(s.get(st(r, "slot_id")), s.get(st(h, "target_slot_id"))));
  }

  /** 在同一事务内把目标名额从暂锁换成新预约，并把原号置为已改约；任一步失败不能只换一半。 */
  public Map<String, Object> confirm(Actor a, String id) {
    var init = h(id, false);
    if (!a.id().equals(init.get("actor_id"))) throw Problem.denied();
    String aid = st(init, "appointment_id");
    var ri = b.row(aid, false);
    i.record(a, ri, "READ", true);
    i.record(a, ri, "RESCHEDULE", true);
    var r = b.row(aid, true);
    b.mustBeBeforeArrival(aid);
    var h = h(id, true);
    String target = st(h, "target_slot_id"), original = st(r, "slot_id");
    s.departmentLock(target);
    s.lock(original, target);
    if ("EXPIRED".equals(h.get("status"))
        || ("PENDING".equals(h.get("status")) && !stamp(h.get("expires_at")).isAfter(d.now())))
      throw new Problem(410, "HOLD_EXPIRED", "暂锁已到期。请查看原号并重新选时段。");
    if (!"PENDING".equals(h.get("status"))) throw Problem.conflict("HOLD_CLOSED", "暂锁已结束，请查询原操作。");
    validOld(r, s.get(original));
    var chosen = s.get(target);
    s.open(chosen);
    b.assertNew(st(r, "patient_id"), target);
    String nid = id("a");
    b.store.finish(aid, clinic.booking.entity.AppointmentStatus.RESCHEDULED);
    b.store.insertActive(nid, st(r, "patient_id"), a.id(), target, aid);
    d.db.update("update slot_hold set status='CONFIRMED' where id=?", id);
    b.event("RESCHEDULED", nid, target, a.id(), st(r, "patient_id"));
    b.event("SWAP_RELEASE", aid, original, null, null);
    b.satisfy(st(r, "patient_id"), chosen);
    return m("oldId", aid, "newId", nid, "status", "ACTIVE");
  }

  /** 只在服务端已判定本次确认失败后收尾。若只是客户端没收到回执，应先用原键查结果。 */
  public void definiteFailure(Actor a, String id) {
    var rows = d.db.queryForList("select * from slot_hold where id=?", id);
    if (rows.isEmpty() || !a.id().equals(rows.get(0).get("actor_id"))) return;
    var init = rows.get(0);
    b.row(st(init, "appointment_id"), true);
    var h = h(id, true);
    if (!"PENDING".equals(h.get("status"))) return;
    s.lock(st(h, "target_slot_id"));
    release(h, stamp(h.get("expires_at")).isAfter(d.now()) ? "FAILED" : "EXPIRED");
  }

  /** 主动放弃只归还目标名额；这不是退号操作，原预约不能被一并取消。 */
  public Map<String, Object> abandon(Actor a, String id) {
    return d.tx.execute(
        t -> {
          var init = h(id, false);
          var ri = b.row(st(init, "appointment_id"), false);
          if (!a.self(st(ri, "patient_id"))) {
            if (!a.id().equals(init.get("actor_id"))) throw Problem.denied();
            i.record(a, ri, "READ", true);
            i.record(a, ri, "RESCHEDULE", true);
          }
          b.row(st(init, "appointment_id"), true);
          var h = h(id, true);
          if ("PENDING".equals(h.get("status"))) {
            s.lock(st(h, "target_slot_id"));
            release(h, stamp(h.get("expires_at")).isAfter(d.now()) ? "ABANDONED" : "EXPIRED");
          }
          return m("holdId", id, "status", h(id, false).get("status"));
        });
  }

  /** 周期性回收超时暂锁。扫描只是找候选，真正释放前还要在事务锁内重查状态和时间。 */
  @Scheduled(fixedDelay = 1000)
  public void clean() {
    for (var init :
        d.db.queryForList(
            "select id,appointment_id from slot_hold where status='PENDING' and"
                + " expires_at<=utc_timestamp(6) limit 75"))
      d.tx.executeWithoutResult(
          t -> {
            b.row(st(init, "appointment_id"), true);
            var h = h(st(init, "id"), true);
            if ("PENDING".equals(h.get("status")) && !stamp(h.get("expires_at")).isAfter(d.now())) {
              s.lock(st(h, "target_slot_id"));
              release(h, "EXPIRED");
            }
          });
  }
}
