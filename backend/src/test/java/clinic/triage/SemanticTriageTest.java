package clinic.triage;

import static clinic.common.Web.m;
import static org.junit.jupiter.api.Assertions.*;

import clinic.common.Problem;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/** 用可控的规则和模型返回值测试业务判断，不下载模型。它能证明回退条件正确，不能证明真实模型的识别效果。 */
class SemanticTriageTest {
  static final String T = "虚构描述";

  static Map<String, Object> row(String id, String tag) {
    return m(
        "tag", tag, "id", "r", "version", 1, "did", id, "name", "样例科室", "reason", "目录理由", "scope",
        "演示范围");
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> body(ResponseEntity<?> e) {
    return (Map<String, Object>) ((Map<?, ?>) e.getBody()).get("data");
  }

  // 用不同于生产配置的固定分数测试“恰好等于阈值”和“略低于阈值”，重点是比较边界，不是拟合阈值。
  @Test
  void exactThresholdMatchesWithCatalogDataButLowOrUnknownDoesNot() throws Exception {
    var responses =
        new ArrayDeque<>(
            List.of(
                new OllamaTags.Prediction("复诊", .8),
                new OllamaTags.Prediction("运动", .79),
                new OllamaTags.Prediction("未发布", .99),
                new OllamaTags.Prediction("", 0)));
    var s =
        new SemanticTriage(
            () -> List.of(row("d1", "复诊"), row("d2", "运动")),
            (text, tags) -> responses.removeFirst(),
            "fixture",
            .8);
    var hit = body(s.suggest(m("text", T)));
    assertEquals("MATCH", hit.get("status"));
    assertEquals("r:1", hit.get("version"));
    assertTrue(hit.get("items").toString().contains("目录理由"));
    for (String why : List.of("LOW_SCORE", "INVALID_TAG", "NO_MATCH")) {
      var v = body(s.suggest(m("text", T)));
      assertEquals("FALLBACK", v.get("status"));
      assertEquals(List.of(), v.get("items"));
      assertEquals(why, v.get("reasonCode"));
    }
  }

  // 模拟推理期间规则变更，确保结果依据最新目录，而不是拿旧目录继续推荐。
  @Test
  void rechecksCatalogAfterModelAndRejectsPrivateFields() throws Exception {
    var snapshots =
        new ArrayDeque<List<Map<String, Object>>>(List.of(List.of(row("d1", "复诊")), List.of()));
    var s =
        new SemanticTriage(
            snapshots::removeFirst,
            (text, tags) -> new OllamaTags.Prediction("复诊", 1),
            "fixture",
            .8);
    assertEquals("INVALID_TAG", body(s.suggest(m("text", T))).get("reasonCode"));
    for (var bad :
        List.of(
            m("text", T, "patientId", "p01"),
            m("text", " "),
            m("text", "a".repeat(501)),
            m("text", true))) {
      assertThrows(Problem.class, () -> s.suggest(bad));
    }
  }

  @Test
  void independentPurposesNeverChooseAFirstDepartment() {
    var service =
        new SemanticTriage(
            () -> {
              throw new AssertionError("no catalog access");
            },
            (text, tags) -> {
              throw new AssertionError("no inference");
            },
            "sample",
            .8);
    assertEquals(
        "MULTIPLE_INTENTS", body(service.suggest(m("text", "我想约这个，也想约另一个门诊"))).get("reasonCode"));
  }

  @Test
  void malformedOutputsCannotProduceCandidates() {
    var mapper = new ObjectMapper();
    for (String raw :
        List.of(
            "{}",
            "{\"tag\":\"A\",\"score\":101}",
            "{\"tag\":\"\",\"score\":82}",
            "{\"tag\":\"A\",\"score\":\"99\"}",
            "{\"tag\":\"A\",\"score\":99,\"reason\":\"X\"}",
            "{\"tag\":\"A\",\"score\":90} {}"))
      assertThrows(OllamaTags.Unusable.class, () -> OllamaTags.parse(mapper, raw));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OllamaTags(mapper, "https://example.org", "x", 3000, true));
  }
}
