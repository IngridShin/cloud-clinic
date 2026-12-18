package clinic.message;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 站内信收件箱。一个人能看到某条通知，不代表永远能打开对应预约；查详情时仍需重新鉴权。 */
@RestController
@RequestMapping("/api/v1/messages")
public class MessageApi {
  final Identity i;
  final Data d;

  public MessageApi(Identity i, Data d) {
    this.i = i;
    this.d = d;
  }

  @GetMapping
  ResponseEntity<?> list(HttpServletRequest r, @RequestParam Map<String, String> p) {
    var a = i.actor(r);
    int size = p.containsKey("size") ? integer(p, "size", 1, 200) : 20,
        page = p.containsKey("page") ? integer(p, "page", 1, 100000) : 1;
    boolean only = "true".equalsIgnoreCase(st(p, "unread"));
    var x =
        d.db.queryForList(
            "select m.id as messageId,case when right(e.event_type,8)='_RELEASE' then"
                + " 'SLOT_AVAILABLE' else e.event_type end as kind, case when"
                + " right(e.event_type,8)='_RELEASE' then e.slot_id else e.ref_id end as refId,"
                + " m.is_read as isRead,m.created_at as createdAt from inbox_message m join"
                + " outbox_event e on e.id=m.event_id where m.recipient_id=? and (?=false or"
                + " m.is_read=false) order by m.created_at desc,m.id desc limit ? offset ?",
            a.id(),
            only,
            size,
            (page - 1) * size);
    for (var m : x) m.put("createdAt", iso(m.get("createdAt")));
    return ok(m("items", x, "page", page, "size", size));
  }

  @PatchMapping("/{id}")
  ResponseEntity<?> read(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestBody(required = false) Map<String, Object> b) {
    var a = i.actor(r);
    if (b == null || !Boolean.TRUE.equals(b.get("read"))) throw Problem.bad("read（仅支持 true）");
    if (!d.exists("select id from inbox_message where id=? and recipient_id=?", id, a.id()))
      throw Problem.missing();
    d.db.update("update inbox_message set is_read=true where id=? and recipient_id=?", id, a.id());
    return ok(m("messageId", id, "isRead", true, "read", true));
  }
}
