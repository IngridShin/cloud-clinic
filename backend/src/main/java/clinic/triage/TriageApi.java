package clinic.triage;

import static clinic.common.Data.*;
import static clinic.common.Web.*;

import clinic.common.*;
import clinic.identity.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class TriageApi {
  final Data d;
  final Identity i;

  public TriageApi(Data d, Identity i) {
    this.d = d;
    this.i = i;
  }

  @PostMapping("/triage")
  ResponseEntity<?> match(@RequestBody Map<String, Object> b) {
    String text = st(b, "text");
    var tags =
        b.containsKey("tags") && !(b.get("tags") instanceof List<?> a && a.isEmpty())
            ? strings(b, "tags", 20)
            : List.<String>of();
    if (text.length() > 500 || (tags.isEmpty() && text.isBlank())) throw Problem.bad("text / tags");
    String input = (text + " " + String.join(" ", tags)).toLowerCase(Locale.ROOT);
    var out = new LinkedHashMap<String, Map<String, Object>>();
    var versions = new ArrayList<String>();
    for (var r :
        d.db.queryForList(
            "select r.id,r.version,r.tags,r.reason,dp.id as"
                + " did,dp.name,coalesce(nullif(dp.scope,''),'待咨询') as scope from triage_rule r"
                + " join department dp on dp.id=r.department_id where r.status='PUBLISHED' and"
                + " dp.status='ACTIVE' order by dp.id,r.id")) {
      var hit =
          Arrays.stream(st(r, "tags").split(","))
              .filter(t -> input.contains(t.toLowerCase(Locale.ROOT)))
              .toList();
      if (!hit.isEmpty()) {
        var item =
            out.computeIfAbsent(
                st(r, "did"),
                k ->
                    m(
                        "departmentId",
                        k,
                        "name",
                        r.get("name"),
                        "scope",
                        r.get("scope"),
                        "matched",
                        new TreeSet<String>(),
                        "reasons",
                        new ArrayList<String>()));
        ((Set<String>) item.get("matched")).addAll(hit);
        ((List<String>) item.get("reasons")).add(st(r, "reason"));
        versions.add(st(r, "id") + ":" + r.get("version"));
      }
    }
    return ok(
        m(
            "items",
            out.values(),
            "version",
            String.join(",", versions),
            "fallback",
            out.isEmpty() ? "未匹配到已发布的演示规则。请查看科室目录，或咨询院区服务台。" : null));
  }

  @GetMapping("/admin/rules")
  ResponseEntity<?> rules(HttpServletRequest r) {
    i.actor(r).staff();
    return ok(
        m(
            "items",
            d.db.queryForList(
                "select id as ruleId,department_id as departmentId,tags,reason,status,version from"
                    + " triage_rule order by id,version desc")));
  }

  @PostMapping("/admin/rules")
  ResponseEntity<?> draft(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return reply(
        201,
        "OK",
        d.tx.execute(
            t -> {
              String dep = req(b, "departmentId", 48), reason = req(b, "reason", 500);
              var tags = strings(b, "tags", 20);
              String joined = String.join(",", tags);
              if (joined.length() > 700) throw Problem.bad("tags");
              d.one("select id from department where id=?", dep);
              String id = b.containsKey("ruleId") ? req(b, "ruleId", 48) : id("rule");
              var old =
                  d.db.queryForList(
                      "select version,status from triage_rule where id=? order by version desc"
                          + " limit 1 for update",
                      id);
              if (b.containsKey("ruleId") && old.isEmpty()) throw Problem.missing();
              if (!old.isEmpty() && "DRAFT".equals(old.get(0).get("status")))
                throw Problem.conflict("DRAFT_EXISTS", "请先处理现有草稿。");
              int v = old.isEmpty() ? 1 : ((Number) old.get(0).get("version")).intValue() + 1;
              d.db.update(
                  "insert into triage_rule values(?,?,?,?,?,'DRAFT')", id, v, dep, joined, reason);
              d.audit(a.id(), "RULE_DRAFT", id, v);
              return m("ruleId", id, "version", v, "status", "DRAFT");
            }));
  }

  @PostMapping("/admin/rules/{id}/publish")
  ResponseEntity<?> publish(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    var a = i.actor(r);
    a.staff();
    return ok(
        d.tx.execute(
            t -> {
              int v = integer(b, "version", 1, Integer.MAX_VALUE);
              var rows =
                  d.db.queryForList(
                      "select * from triage_rule where id=? and version=? for update", id, v);
              if (rows.isEmpty() || !"DRAFT".equals(rows.get(0).get("status")))
                throw Problem.conflict("VERSION_CONFLICT", "草稿版本已变化，请刷新。");
              if (!d.exists(
                  "select id from department where id=? and status='ACTIVE' for share",
                  rows.get(0).get("department_id"))) throw Problem.bad("departmentId（科室已停用）");
              d.db.update(
                  "update triage_rule set status='ARCHIVED' where id=? and status='PUBLISHED'", id);
              d.db.update(
                  "update triage_rule set status='PUBLISHED' where id=? and version=?", id, v);
              d.audit(a.id(), "RULE_PUBLISH", id, v);
              return m("ruleId", id, "version", v, "status", "PUBLISHED");
            }));
  }
}
