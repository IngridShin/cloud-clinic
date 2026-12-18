package clinic.common;

import static clinic.common.Web.m;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 小型公共数据访问组件：封装参数校验、时间转换、单行查询及事务模板。具体业务规则保留在各服务中。 */
@Component
public class Data {
  public final JdbcTemplate db;
  public final TransactionTemplate tx;
  public final ObjectMapper json;

  public Data(JdbcTemplate db, PlatformTransactionManager tm, ObjectMapper json) {
    this.db = db;
    this.json = json;
    tx = new TransactionTemplate(tm);
    tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  public static String id(String prefix) {
    return prefix + "-" + UUID.randomUUID();
  }

  public static String sha(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public String encode(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (Exception e) {
      throw new IllegalArgumentException(e);
    }
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> decode(String s) {
    try {
      return json.readValue(s, LinkedHashMap.class);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static String st(Map<String, ?> m, String k) {
    Object v = m.get(k);
    return v == null ? "" : v.toString();
  }

  public static String req(Map<String, ?> m, String k, int n) {
    Object x = m.get(k);
    if (!(x instanceof String s) || s.isBlank() || s.length() > n) throw Problem.bad(k);
    return s.strip();
  }

  public static int integer(Map<String, ?> m, String k, int min, int max) {
    String s = st(m, k);
    int n;
    try {
      n = Integer.parseInt(s);
    } catch (NumberFormatException e) {
      throw Problem.bad(k);
    }
    if (n < min || n > max) throw Problem.bad(k);
    return n;
  }

  public static List<String> strings(Map<String, ?> m, String k, int limit) {
    if (!(m.get(k) instanceof List<?> a) || a.isEmpty() || a.size() > limit) throw Problem.bad(k);
    var list = new ArrayList<String>();
    for (var v : a) {
      if (!(v instanceof String s) || s.isBlank() || s.length() > 80 || s.contains(","))
        throw Problem.bad(k);
      list.add(s.strip());
    }
    return list.stream().distinct().sorted().toList();
  }

  public static LocalDateTime stamp(Object a) {
    if (a instanceof LocalDateTime t) return t;
    if (a instanceof java.sql.Timestamp t) return t.toLocalDateTime();
    return LocalDateTime.parse(a.toString().replace(" ", "T"));
  }

  public static String iso(Object ts) {
    return stamp(ts).atOffset(ZoneOffset.UTC).toString();
  }

  public static LocalDateTime parseTime(String ts) {
    return OffsetDateTime.parse(ts).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
  }

  /** 以数据库的 UTC 时钟判定截止与过期，避免浏览器时钟偏差改变业务结论。 */
  public LocalDateTime now() {
    return db.queryForObject("select utc_timestamp(6)", LocalDateTime.class);
  }

  /** 取查询结果第一行，未找到统一上报 404；调用方应通过唯一键或排序确定希望读取的记录。 */
  public Map<String, Object> one(String q, Object... a) {
    var l = db.queryForList(q, a);
    if (l.isEmpty()) throw Problem.missing();
    return l.get(0);
  }

  public boolean exists(String q, Object... a) {
    return !db.queryForList(q, a).isEmpty();
  }

  public void audit(String account, String action, String ref, int v) {
    db.update(
        "insert into admin_audit(actor_id,action_name,ref_id,version) values(?,?,?,?)",
        account,
        action,
        ref,
        v);
  }
}
