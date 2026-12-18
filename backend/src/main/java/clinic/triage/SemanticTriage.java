package clinic.triage;

import static clinic.common.Web.*;

import clinic.common.Problem;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 辅助选科的只读入口。模型负责识别虚构诉求的标签；规则库负责决定有哪些科室可显示，而不是让模型“诊断”。 */
@RestController
@RequestMapping("/api/v1/triage")
public final class SemanticTriage {
  @FunctionalInterface
  interface Mapper {
    OllamaTags.Prediction predict(String text, List<String> tags) throws OllamaTags.Unusable;
  }

  private final java.util.function.Supplier<List<Map<String, Object>>> rules;
  private final String model;
  private final Mapper ai;
  private final double minimum;

  @org.springframework.beans.factory.annotation.Autowired
  public SemanticTriage(
      RuleCatalog rules, OllamaTags ai, @Value("${clinic.ai.threshold:0.90}") double minimum) {
    this(rules::current, ai::predict, ai.model, minimum);
  }

  SemanticTriage(
      java.util.function.Supplier<List<Map<String, Object>>> rules,
      Mapper ai,
      String model,
      double minimum) {
    this.model = model;
    if (!Double.isFinite(minimum) || minimum < 0 || minimum > 1)
      throw new IllegalArgumentException("AI threshold must be between 0 and 1");
    this.rules = rules;
    this.ai = ai;
    this.minimum = minimum;
  }

  // Conservative abstention only: these structural signals never choose a positive tag or
  // department.
  private static final java.util.regex.Pattern COMPOUND =
      java.util.regex.Pattern.compile(
          "(?:分别|分开|同时).{0,16}(?:约|挂|看|咨询|预约)|(?:两件|两个不同).{0,12}(?:事|科|问题|目标)|"
              + "(?:一件事|其一|一是).{1,100}(?:一件事|其二|二是)|"
              + "(?:既|想|要|需要|咨询|预约).{1,100}(?:也想|又要|又想|还要|还想|另外|都想约|都要约)");

  /** 先取得可用标签，再检查模型返回的标签与分数；通过后重读规则，避免推理期间停用的科室重新出现。 */
  @PostMapping("/semantic")
  ResponseEntity<?> suggest(@RequestBody Map<String, Object> input) {
    if (input == null
        || input.size() != 1
        || !(input.get("text") instanceof String s)
        || s.isBlank()
        || s.codePointCount(0, s.length()) > 500)
      throw Problem.bad("只提交 1–500 字的虚构描述 text，请勿包含身份或病历资料");
    if (COMPOUND.matcher(s).find()) return fallback("MULTIPLE_INTENTS");
    var initial = rules.get();
    var tags = initial.stream().map(r -> r.get("tag").toString()).distinct().sorted().toList();
    if (tags.isEmpty()) return fallback("NO_MATCH");
    // Bound the catalog sent to the small local model; unusable results always fall back.
    if (tags.size() > 48 || tags.stream().mapToInt(String::length).sum() > 420)
      return fallback("CATALOG_LIMIT");
    try {
      var p = ai.predict(s.strip(), tags);
      if (p.tag().isEmpty()) return fallback("NO_MATCH");
      if (!tags.contains(p.tag())) return fallback("INVALID_TAG");
      if (p.score() < minimum) return fallback("LOW_SCORE");
      // A rule may have been archived or a department disabled *during* inference.
      var matched = RuleCatalog.select(rules.get(), p.tag()::equals);
      if (matched.items().isEmpty()) return fallback("INVALID_TAG");
      return ok(
          m(
              "status",
              "MATCH",
              "items",
              matched.items(),
              "version",
              matched.version(),
              "fallback",
              null,
              "score",
              p.score(),
              "model",
              model,
              "promptVersion",
              OllamaTags.PROMPT_VERSION));
    } catch (OllamaTags.Unusable e) {
      return fallback(e.code);
    }
  }

  /** 低分、超时或输出无效都返回可解释的手动入口，不返回伪造候选，也不创建预约。 */
  private ResponseEntity<?> fallback(String code) {
    String why =
        switch (code) {
          case "TIMEOUT" -> "AI 响应超时";
          case "LOW_SCORE" -> "标签匹配分数不足";
          case "INVALID_TAG" -> "标签不在当前已发布的可用规则中";
          case "MULTIPLE_INTENTS" -> "描述可能包含多个目的，请分开描述或手动选科";
          case "NO_MATCH" -> "没有找到可靠的单一标签";
          case "INVALID_OUTPUT" -> "模型没有返回有效的匹配结果";
          case "BUSY" -> "本地模型正在处理其他请求";
          case "MODEL_CHANGED" -> "本地模型版本与已配置的演示版本不同";
          case "AI_DISABLED" -> "本次未启用本地 AI";
          case "CATALOG_LIMIT" -> "可用标签超过本地模型输入上限";
          default -> "本地 AI 服务不可用";
        };
    return ok(
        m(
            "status",
            "FALLBACK",
            "items",
            List.of(),
            "version",
            "",
            "reasonCode",
            code,
            "fallback",
            why + "。请手动选择科室、使用原标签匹配，或咨询院区服务台。"));
  }
}
