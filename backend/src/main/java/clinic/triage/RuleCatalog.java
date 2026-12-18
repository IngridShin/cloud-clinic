package clinic.triage;

import static clinic.common.Data.st;
import static clinic.common.Web.m;

import clinic.common.Data;
import java.util.*;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * Only published rules of enabled departments participate. Reasons always come from the catalog.
 */
@Component
public final class RuleCatalog {
  private final Data data;

  public RuleCatalog(Data data) {
    this.data = data;
  }

  static final String ELIGIBLE_ROWS =
      "select r.id,r.version,t.tag,r.reason,dp.id as did,dp.name,"
          + "coalesce(nullif(dp.scope,''),'待咨询') as scope from triage_rule r "
          + "join triage_rule_tag t on t.rule_id=r.id and t.version=r.version "
          + "join department dp on dp.id=r.department_id where r.status='PUBLISHED' "
          + "and dp.status='ACTIVE' order by dp.id,r.id,r.version,t.display_order";

  List<Map<String, Object>> current() {
    return data.db.queryForList(ELIGIBLE_ROWS);
  }

  record Candidate(
      String id, String name, String scope, Set<String> tags, Map<String, String> reasons) {}

  record Result(List<Map<String, Object>> items, String version) {}

  /** 把命中标签的规则按科室聚合，去重标签，同一规则版本只列一次理由；科室与理由均取自数据库。 */
  static Result select(List<Map<String, Object>> rows, Predicate<String> accepts) {
    var out = new LinkedHashMap<String, Candidate>();
    var versions = new LinkedHashSet<String>();
    for (var r : rows) {
      String tag = st(r, "tag");
      if (!accepts.test(tag)) continue;
      String version = st(r, "id") + ":" + st(r, "version");
      var c =
          out.computeIfAbsent(
              st(r, "did"),
              id ->
                  new Candidate(
                      id, st(r, "name"), st(r, "scope"), new TreeSet<>(), new LinkedHashMap<>()));
      c.tags().add(tag);
      c.reasons().putIfAbsent(version, st(r, "reason"));
      versions.add(version);
    }
    return new Result(
        out.values().stream()
            .map(
                c ->
                    m(
                        "departmentId",
                        c.id(),
                        "name",
                        c.name(),
                        "scope",
                        c.scope(),
                        "matched",
                        c.tags(),
                        "reasons",
                        c.reasons().values()))
            .toList(),
        String.join(",", versions));
  }
}
