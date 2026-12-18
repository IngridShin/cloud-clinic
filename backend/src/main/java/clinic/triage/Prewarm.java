package clinic.triage;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

/**
 * Operator command, not a web route. Warms weights and the shared classification prompt, never
 * projects a result to a user.
 */
public final class Prewarm {
  private Prewarm() {}

  /** 单独的部署准备步骤：用中性虚构内容预热模型，降低首次冷启动的等待；不放宽患者请求的时间限制。 */
  public static void main(String[] ignored) {
    try {
      var env = System.getenv();
      var tags = new TreeSet<String>();
      try (var db =
          DriverManager.getConnection(
              env.getOrDefault("CLINIC_DB_URL", "jdbc:mysql://127.0.0.1:3306/cloud_clinic"),
              env.getOrDefault("CLINIC_DB_USER", "clinic"),
              env.get("CLINIC_DB_PASSWORD"))) {
        db.setReadOnly(true);
        try (var st = db.prepareStatement(RuleCatalog.ELIGIBLE_ROWS);
            var rows = st.executeQuery()) {
          while (rows.next()) tags.add(rows.getString("tag"));
        }
      }
      if (tags.isEmpty()
          || tags.size() > 48
          || tags.stream().mapToInt(String::length).sum() > 420) {
        System.err.println("No eligible vocabulary for local model warm-up.");
        System.exit(2);
      }
      // The separate 60 s preparation budget is never used by the patient endpoint.
      var ai =
          new OllamaTags(
              new ObjectMapper(),
              env.getOrDefault("CLINIC_OLLAMA_URL", "http://127.0.0.1:11434"),
              "qwen3:4b-instruct",
              60000,
              true);
      ai.predict("这是一次演示准备，我暂时没有选择门诊的需求。", List.copyOf(tags));
      System.out.println(
          "Local model and active-label prompt are warm; no department or appointment was"
              + " selected.");
    } catch (Exception ex) {
      // Do not expose submitted text, stack traces or connection details in the operator's output.
      System.err.println("Local prompt warm-up unavailable. Manual navigation remains available.");
      System.exit(2);
    }
  }
}
