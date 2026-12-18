package clinic.booking;
import clinic.identity.*;import static clinic.common.Web.*;import java.util.*;import jakarta.servlet.http.HttpServletRequest;import org.springframework.web.bind.annotation.*;import org.springframework.http.*;
@RestController @RequestMapping("/api/v1/holds") public class HoldApi {
 final Holds h;final Identity i;final Operations o;public HoldApi(Holds h,Identity i,Operations o){this.h=h;this.i=i;this.o=o;}
 @PostMapping ResponseEntity<?> create(HttpServletRequest r,@RequestBody Map<String,Object>x){var a=i.actor(r);return o.execute(a,r.getHeader("Idempotency-Key"),"POST /holds",x,201,()->h.create(a,x));}
 @GetMapping("/{id}") ResponseEntity<?> view(HttpServletRequest r,@PathVariable String id){return ok(h.view(i.actor(r),id));}
 @PostMapping("/{id}/confirm") ResponseEntity<?> confirm(HttpServletRequest r,@PathVariable String id,@RequestBody(required=false)Map<String,Object>x){var a=i.actor(r);return o.execute(a,r.getHeader("Idempotency-Key"),"POST /holds/"+id+"/confirm",x==null?Map.of():x,200,()->h.confirm(a,id),()->h.definiteFailure(a,id));}
 @DeleteMapping("/{id}") ResponseEntity<?> abandon(HttpServletRequest r,@PathVariable String id){return ok(h.abandon(i.actor(r),id));}
}
