package clinic.outpatient;

import static clinic.common.Web.*;

import clinic.identity.Identity;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * 院内 HTTP 接口与门诊服务之间的薄适配层。请求身份从已登录会话取得，不让前端指定操作者。 例如页面调用 POST /registrations 后，这里解析请求，再由
 * Outpatient.register 校验预约并登记。
 */
@RestController
@RequestMapping("/api/v1/outpatient")
public class OutpatientApi {
  final Identity i;
  final Outpatient s;
  final ClinicalLog log;
  final Admissions admissions;
  final Reconciliation reports;

  OutpatientApi(
      Identity i, Outpatient s, ClinicalLog log, Admissions admissions, Reconciliation reports) {
    this.log = log;
    this.admissions = admissions;
    this.reports = reports;
    this.i = i;
    this.s = s;
  }

  @GetMapping("/queue")
  Object queue(HttpServletRequest r, @RequestParam(defaultValue = "") String q) {
    var a = i.actor(r);
    return ok(log.call(a, "QUEUE", q, () -> m("items", s.work(a, q.strip()))));
  }

  @GetMapping("/visits/{v}")
  Object visit(HttpServletRequest r, @PathVariable String v) {
    var a = i.actor(r);
    return ok(log.call(a, "VISIT_QUERY", v, () -> s.visit(a, v)));
  }

  @PostMapping("/registrations/preview")
  Object preview(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(
        log.call(
            a, "REGISTER_PREVIEW", String.valueOf(b.get("appointmentId")), () -> s.preview(a, b)));
  }

  @PostMapping("/registrations")
  Object register(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(
        log.call(a, "REGISTER", String.valueOf(b.get("appointmentId")), () -> s.register(a, b)));
  }

  @PostMapping("/visits/{v}/charge")
  Object charge(HttpServletRequest r, @PathVariable String v) {
    var a = i.actor(r);
    return ok(log.call(a, "CHARGE", v, () -> s.charge(a, v)));
  }

  @PutMapping("/visits/{v}/chart")
  Object chart(HttpServletRequest r, @PathVariable String v, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(log.call(a, "CHART", v, () -> s.saveChart(a, v, b)));
  }

  @PostMapping("/visits/{v}/orders")
  Object issue(HttpServletRequest r, @PathVariable String v, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(log.call(a, "SIGN", v, () -> s.issue(a, v, b)));
  }

  /** 此处的路径参数是单号，不是就诊号；执行岗的单据类型和写入权限由服务端重查。 */
  @PutMapping("/orders/{o}/fulfillment")
  Object execute(HttpServletRequest r, @PathVariable String o, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(log.call(a, "EXECUTE", o, () -> s.execute(a, o, b)));
  }

  @PostMapping("/visits/{v}/orders/{o}/review")
  Object review(HttpServletRequest r, @PathVariable String v, @PathVariable String o) {
    var a = i.actor(r);
    return ok(log.call(a, "REVIEW", o, () -> s.review(a, v, o)));
  }

  @PostMapping("/visits/{v}/close")
  Object close(HttpServletRequest r, @PathVariable String v) {
    var a = i.actor(r);
    return ok(log.call(a, "CLOSE", v, () -> s.close(a, v)));
  }

  @PostMapping("/visits/{v}/transfer")
  Object transfer(
      HttpServletRequest r, @PathVariable String v, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(log.call(a, "TRANSFER", v, () -> admissions.apply(a, v, b)));
  }

  @GetMapping("/transfers")
  Object find(HttpServletRequest r, @RequestParam(defaultValue = "") String q) {
    var a = i.actor(r);
    return ok(log.call(a, "TRANSFER_QUERY", q, () -> m("items", admissions.list(a, q.strip()))));
  }

  @PostMapping("/transfers/{ref}/admit")
  Object admit(HttpServletRequest r, @PathVariable String ref, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    return ok(log.call(a, "ADMIT", ref, () -> admissions.admit(a, ref, b)));
  }

  @GetMapping("/reconciliation")
  Object totals(
      HttpServletRequest r, @RequestParam String campus, @RequestParam java.time.LocalDate day) {
    return ok(reports.daily(i.actor(r), campus, day));
  }

  @GetMapping("/audit")
  Object audit(HttpServletRequest r, @RequestParam String ref) {
    return ok(m("items", log.find(i.actor(r), ref.strip())));
  }
}
