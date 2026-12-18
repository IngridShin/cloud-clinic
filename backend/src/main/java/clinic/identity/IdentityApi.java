package clinic.identity;

import static clinic.common.Web.*;

import clinic.common.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 会话生命周期入口：登录得到临时令牌，退出使该令牌失效。可选就诊人清单由服务端按授权生成。 */
@RestController
@RequestMapping("/api/v1")
public class IdentityApi {
  final Identity i;
  private final ApplicationAvailability availability;

  public IdentityApi(Identity i, ApplicationAvailability availability) {
    this.availability = availability;
    this.i = i;
  }

  /** 端口可连不等于可登录。Spring 会在所有初始化事务提交后才进入 ACCEPTING_TRAFFIC。 */
  @GetMapping("/ready")
  ResponseEntity<?> ready() {
    if (availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC) {
      try {
        if (i.d.exists("select id from account where id='op-admission'"))
          return ok(m("ready", true));
      } catch (DataAccessException unavailable) {
        // 不暴露连接信息；探测失败只表示稍后应重试，不改写数据。
      }
    }
    return reply(503, "STARTING", m("ready", false));
  }

  @PostMapping("/sessions")
  ResponseEntity<?> login(@RequestBody Map<String, Object> b) {
    if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC)
      throw new Problem(503, "STARTING", "演示岗位正在初始化，请稍后重试。");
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
