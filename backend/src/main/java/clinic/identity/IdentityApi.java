package clinic.identity;
import clinic.common.*;import static clinic.common.Web.*;import jakarta.servlet.http.HttpServletRequest;import java.util.*;import org.springframework.web.bind.annotation.*;import org.springframework.http.*;
@RestController @RequestMapping("/api/v1") public class IdentityApi {
 final Identity i;public IdentityApi(Identity i){this.i=i;}
 @PostMapping("/sessions") ResponseEntity<?> login(@RequestBody Map<String,Object>b){return ok(i.login(b));}
 @DeleteMapping("/sessions") ResponseEntity<?> logout(HttpServletRequest r){i.logout(r);return ok(m("status","LOGGED_OUT"));}
 @GetMapping("/patients") ResponseEntity<?> patients(HttpServletRequest r){return ok(m("items",i.patients(i.actor(r))));}
}
