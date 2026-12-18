package clinic.identity;

import static clinic.common.Web.*;

import clinic.common.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class IdentityApi {
  final Identity i;

  public IdentityApi(Identity i) {
    this.i = i;
  }

  @PostMapping("/sessions")
  ResponseEntity<?> login(@RequestBody Map<String, Object> b) {
    return ok(i.login(b));
  }

  @DeleteMapping("/sessions")
  ResponseEntity<?> logout(HttpServletRequest r) {
    i.logout(r);
    return ok(m("status", "LOGGED_OUT"));
  }

  @GetMapping("/patients")
  ResponseEntity<?> patients(HttpServletRequest r) {
    return ok(m("items", i.patients(i.actor(r))));
  }
}
