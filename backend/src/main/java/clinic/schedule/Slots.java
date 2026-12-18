package clinic.schedule;

import static clinic.common.Data.*;
import static clinic.common.Web.m;

import clinic.common.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** 号源读写共用的查询口径。预约、改约和候补都通过同样的科室、时段和余号定义工作。 */
@Service
public class Slots {
  public final Data d;

  public Slots(Data d) {
    this.d = d;
  }

  // 可约数 = 时段容量 − 有效预约数 − 未过期的暂锁数。例：5 个名额减去 2 个预约和 1 个锁，余 2 个。
  public static final String AVAILABLE =
      "(s.capacity-(select count(*) from appointment a where a.slot_id=s.id and"
          + " a.status='ACTIVE')-(select count(*) from slot_hold h where h.target_slot_id=s.id and"
          + " h.status='PENDING' and h.expires_at>utc_timestamp(6)))";
  static final String BASE =
      " from slot s join schedule sc on sc.id=s.schedule_id join doctor dr on dr.id=sc.doctor_id"
          + " join department dp on dp.id=dr.department_id join campus c on c.id=sc.campus_id left"
          + " join dept_guide g on g.department_id=dp.id and g.campus_id=c.id";
  static final String FIELDS =
      "s.id as slotId, sc.id as scheduleId, dr.id as doctorId,dr.name as doctorName,dp.id as"
          + " departmentId,dp.name as departmentName,c.id as campusId,c.name as"
          + " campusName,s.starts_at as startsAt,s.ends_at as endsAt,sc.local_day as"
          + " day,s.fee,s.capacity,sc.cancel_cutoff as cancelCutoff,sc.reschedule_cutoff as"
          + " rescheduleCutoff,coalesce(nullif(sc.guide_override,''),nullif(g.guide,''),'待咨询') as"
          + " guide,sc.status as scheduleStatus,dp.status as"
          + " departmentStatus,if(time(s.starts_at+interval 8 hour)<'12:00:00','AM','PM') as"
          + " period, "
          + AVAILABLE
          + " as remaining";
  static final String OPEN =
      " dp.status='ACTIVE' and sc.status='OPEN' and s.starts_at>utc_timestamp(6)";

  Map<String, Object> convert(Map<String, Object> r) {
    var out = new LinkedHashMap<>(r);
    for (String k : List.of("startsAt", "endsAt", "rescheduleCutoff", "cancelCutoff"))
      out.put(k, iso(r.get(k)));
    out.put("day", r.get("day").toString());
    return out;
  }

  public Map<String, Object> get(String id) {
    return convert(d.one("select " + FIELDS + BASE + " where s.id=?", id));
  }

  /** 对目标科室加共享锁，防止“刚通过启用校验，写预约时科室却已经停用”的时间差。 */
  public void departmentLock(String slot) {
    var x = get(slot);
    d.one("select id from department where id=? for share", x.get("departmentId"));
  }

  /** 去重后按编号固定顺序锁多个时段，减少两笔反方向改约相互等待的机会。 */
  public void lock(String... ids) {
    for (var id : Arrays.stream(ids).distinct().sorted().toList())
      d.one("select id from slot where id=? for update", id);
  }

  public void open(Map<String, Object> s) {
    if (!"ACTIVE".equals(s.get("departmentStatus")))
      throw Problem.conflict("DEPARTMENT_INACTIVE", "目标科室已停用；原预约仍保留。");
    if (!"OPEN".equals(s.get("scheduleStatus")) || !parseTime(st(s, "startsAt")).isAfter(d.now()))
      throw Problem.conflict("SLOT_CLOSED", "目标时段不再开放。");
  }

  /** 开放且未到开始时间只是第一关；free 额外要求仍有名额。确认改约已持有暂锁，不应再扣一次。 */
  public void free(Map<String, Object> s) {
    open(s);
    if (((Number) s.get("remaining")).intValue() < 1)
      throw Problem.conflict("SLOT_FULL", "该时段已满，请选备选或登记候补。");
  }

  /** 从同一套过滤条件生成总数和分页明细，避免页面显示的总条数与当前筛选条件对不上。 */
  public Map<String, Object> list(Map<String, String> p) {
    String dep = req(p, "departmentId", 48), from = req(p, "from", 10), to = req(p, "to", 10);
    LocalDate f = LocalDate.parse(from), t = LocalDate.parse(to);
    if (t.isBefore(f) || t.isAfter(f.plusDays(366))) throw Problem.bad("from / to（最长366天）");
    var sql = new StringBuilder(" where " + OPEN + " and dp.id=? and sc.local_day between ? and ?");
    var args = new ArrayList<Object>(List.of(dep, from, to));
    for (var entry : Map.of("doctorId", "dr.id", "campusId", "c.id").entrySet())
      if (!st(p, entry.getKey()).isBlank()) {
        sql.append(" and " + entry.getValue() + "=?");
        args.add(p.get(entry.getKey()));
      }
    if (!st(p, "feeMax").isBlank()) {
      sql.append(" and s.fee<=?");
      args.add(integer(p, "feeMax", 0, Integer.MAX_VALUE));
    }
    String period = st(p, "period");
    if (!period.isBlank()) {
      if (!Set.of("AM", "PM").contains(period)) throw Problem.bad("period");
      sql.append(" and if(time(s.starts_at+interval 8 hour)<'12:00:00','AM','PM')=?");
      args.add(period);
    }
    int size = p.containsKey("size") ? integer(p, "size", 1, 200) : 20,
        page = p.containsKey("page") ? integer(p, "page", 1, 100000) : 1;
    var total = d.db.queryForObject("select count(*)" + BASE + sql, Long.class, args.toArray());
    args.add(size);
    args.add((page - 1) * size);
    return m(
        "items",
        d
            .db
            .queryForList(
                "select "
                    + FIELDS
                    + BASE
                    + sql
                    + " order by s.starts_at,dr.id,s.id limit ? offset ?",
                args.toArray())
            .stream()
            .map(this::convert)
            .toList(),
        "total",
        total,
        "page",
        page,
        "size",
        size);
  }
}
