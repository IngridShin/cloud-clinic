package clinic.booking;

import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/**
 * 预约的 HTTP 入口。控制器取出已登录操作者并交给业务服务，不直接计算余号。
 * 理解一次挂号的顺序：先读本类的 book，再看 Operations.execute 和 Bookings.book。
 */
@RestController
@RequestMapping("/api/v1")
public class BookingApi {
  final Identity i;
  final Bookings b;
  final Operations o;

  public BookingApi(Identity i, Bookings b, Operations o) {
    this.i = i;
    this.b = b;
    this.o = o;
  }

  @GetMapping("/appointments")
  ResponseEntity<?> list(
      HttpServletRequest r,
      @RequestParam String patientId,
      @RequestParam(defaultValue = "") String status) {
    return ok(m("items", b.list(i.actor(r), patientId, status)));
  }

  @GetMapping("/appointments/{id}")
  ResponseEntity<?> det(HttpServletRequest r, @PathVariable String id) {
    return ok(b.detail(i.actor(r), id));
  }

  /** 提交预约意图。客户端断网时可能没看到回执；再次使用相同操作标识，不会再约一份。 */
  @PostMapping("/appointments")
  ResponseEntity<?> book(HttpServletRequest r, @RequestBody Map<String, Object> x) {
    var a = i.actor(r);
    return o.execute(
        a, r.getHeader("Idempotency-Key"), "POST /appointments", x, 201, () -> b.book(a, x));
  }

  @PostMapping("/appointments/{id}/cancel")
  ResponseEntity<?> cancel(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestBody(required = false) Map<String, Object> body) {
    var a = i.actor(r);
    return o.execute(
        a,
        r.getHeader("Idempotency-Key"),
        "POST /appointments/" + id + "/cancel",
        body == null ? Map.of() : body,
        200,
        () -> b.cancel(a, id));
  }

  /** 只查询之前那次写操作的状态，不触发重新挂号、退号或改约。 */
  @GetMapping("/operations/{key}")
  ResponseEntity<?> op(HttpServletRequest r, @PathVariable String key) {
    return ok(o.get(i.actor(r), key));
  }
}
