package clinic.booking;

import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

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

  @GetMapping("/operations/{key}")
  ResponseEntity<?> op(HttpServletRequest r, @PathVariable String key) {
    return ok(o.get(i.actor(r), key));
  }
}
