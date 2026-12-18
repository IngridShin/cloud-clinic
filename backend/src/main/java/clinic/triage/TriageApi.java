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
    // One result set fixes the rule-version/tag snapshot for an entire match.
    String lastVersion = null;
    for (var r :
        d.db.queryForList(
            "select r.id,r.version,t.tag,r.reason,dp.id as"
                + " did,dp.name,coalesce(nullif(dp.scope,''),'待咨询') as scope from triage_rule r"
                + " join triage_rule_tag t on t.rule_id=r.id and t.version=r.version join"
                + " department dp on dp.id=r.department_id where r.status='PUBLISHED' and"
                + " dp.status='ACTIVE' order by dp.id,r.id,r.version,t.display_order")) {
      String tag = st(r, "tag");
      if (!input.contains(tag.toLowerCase(Locale.ROOT))) continue;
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
      ((Set<String>) item.get("matched")).add(tag);
      String version = st(r, "id") + ":" + r.get("version");
      if (!version.equals(lastVersion)) {
        ((List<String>) item.get("reasons")).add(st(r, "reason"));
        versions.add(version);
        lastVersion = version;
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
    // GET historically exposes a display string. Parent and tags now come from one joined read.
    var records = new LinkedHashMap<RuleVersion, Map<String, Object>>();
    var labels = new HashMap<RuleVersion, StringJoiner>();
    for (var row :
        d.db.queryForList(
            "select r.id as ruleId,r.department_id as"
                + " departmentId,r.reason,r.status,r.version,t.tag from triage_rule r join"
                + " triage_rule_tag t on t.rule_id=r.id and t.version=r.version order by"
                + " r.id,r.version desc,t.display_order")) {
      var key = new RuleVersion(st(row, "ruleId"), ((Number) row.get("version")).intValue());
      String tag = (String) row.remove("tag");
      records.putIfAbsent(key, row);
      labels.computeIfAbsent(key, k -> new StringJoiner(",")).add(tag);
    }
    records.forEach((key, row) -> row.put("tags", labels.get(key).toString()));
    return ok(m("items", records.values()));
  }

  record RuleVersion(String id, int version) {}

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
              int displayLength = tags.stream().mapToInt(String::length).sum() + tags.size() - 1;
              if (displayLength > 700) throw Problem.bad("tags");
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
                  "insert into triage_rule(id,version,department_id,reason,status)"
                      + " values(?,?,?,?,'DRAFT')",
                  id,
                  v,
                  dep,
                  reason);
              for (int n = 0; n < tags.size(); n++)
                d.db.update(
                    "insert into triage_rule_tag(rule_id,version,tag,display_order)"
                        + " values(?,?,?,?)",
                    id,
                    v,
                    tags.get(n),
                    n + 1);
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
