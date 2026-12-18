package clinic.catalog;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.schedule.Slots;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 公开目录和排班查询入口。列表供用户挑选，看到有号并不保留名额，提交预约时必须再校验。 */
@RestController
@RequestMapping("/api/v1")
public class CatalogApi {
  final Data d;
  final Slots s;

  public CatalogApi(Data d, Slots s) {
    this.d = d;
    this.s = s;
  }

  @GetMapping("/campuses")
  ResponseEntity<?> campuses() {
    return ok(m("items", d.db.queryForList("select id as campusId,name from campus order by id")));
  }

  @GetMapping("/departments")
  ResponseEntity<?> deps(@RequestParam Map<String, String> p) {
    String c = st(p, "campusId"), kw = st(p, "keyword");
    return ok(
        m(
            "items",
            d.db.queryForList(
                "select dp.id as departmentId,name,coalesce(nullif(scope,''),'待咨询') as"
                    + " scope,coalesce(nullif(limits_text,''),'待咨询') as limits,status,version from"
                    + " department dp where status='ACTIVE' and name like ? and (?='' or"
                    + " exists(select 1 from dept_guide g where g.department_id=dp.id and"
                    + " g.campus_id=?)) order by name",
                "%" + kw + "%",
                c,
                c)));
  }

  @GetMapping("/doctors")
  ResponseEntity<?> docs(@RequestParam String departmentId) {
    return ok(
        m(
            "items",
            d.db.queryForList(
                "select dr.id as doctorId,dr.name,coalesce(nullif(dr.scope,''),'待咨询') as"
                    + " scope,coalesce((select group_concat(distinct c.name order by c.name"
                    + " separator '、') from schedule sc join campus c on c.id=sc.campus_id where"
                    + " sc.doctor_id=dr.id),'待咨询') as campuses from doctor dr join department dp on"
                    + " dp.id=dr.department_id where dp.status='ACTIVE' and dp.id=? order by dr.id",
                departmentId)));
  }

  @GetMapping("/slots/{id}")
  ResponseEntity<?> slot(@PathVariable String id) {
    var row = s.get(id);
    s.open(row);
    return ok(row);
  }

  @GetMapping("/slots")
  ResponseEntity<?> slots(@RequestParam Map<String, String> p) {
    return ok(s.list(p));
  }
}
