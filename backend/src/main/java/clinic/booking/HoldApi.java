package clinic.booking;

import static clinic.common.Web.*;

import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 安全改约的接口。POST 建锁不等于换号；确认接口才提交换号；DELETE 只是放弃这次暂锁。 */
@RestController
@RequestMapping("/api/v1/holds")
public class HoldApi {
  final Holds h;
  final Identity i;
  final Operations o;

  public HoldApi(Holds h, Identity i, Operations o) {
    this.h = h;
    this.i = i;
    this.o = o;
  }

  @PostMapping
  ResponseEntity<?> create(HttpServletRequest r, @RequestBody Map<String, Object> x) {
    var a = i.actor(r);
    return o.execute(
        a, r.getHeader("Idempotency-Key"), "POST /holds", x, 201, () -> h.create(a, x));
  }

  @GetMapping("/{id}")
  ResponseEntity<?> view(HttpServletRequest r, @PathVariable String id) {
    return ok(h.view(i.actor(r), id));
  }

  /** 确认使用与原请求对应的幂等键。明确失败才回收尚存暂锁，连接中断不能被当成业务失败。 */
  @PostMapping("/{id}/confirm")
  ResponseEntity<?> confirm(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestBody(required = false) Map<String, Object> x) {
    var a = i.actor(r);
    return o.execute(
        a,
        r.getHeader("Idempotency-Key"),
        "POST /holds/" + id + "/confirm",
        x == null ? Map.of() : x,
        200,
        () -> h.confirm(a, id),
        () -> h.definiteFailure(a, id));
  }

  @DeleteMapping("/{id}")
  ResponseEntity<?> abandon(HttpServletRequest r, @PathVariable String id) {
    return ok(h.abandon(i.actor(r), id));
  }
}
