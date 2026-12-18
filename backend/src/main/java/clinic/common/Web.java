package clinic.common;

import java.util.*;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class Web {
  public static Map<String, Object> m(Object... kv) {
    var m = new LinkedHashMap<String, Object>();
    for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
    return m;
  }

  public static ResponseEntity<?> reply(int http, String code, Object data) {
    return ResponseEntity.status(http)
        .header("Cache-Control", "no-store")
        .body(m("requestId", UUID.randomUUID().toString(), "code", code, "data", data));
  }

  public static ResponseEntity<?> ok(Object data) {
    return reply(200, "OK", data);
  }

  @ExceptionHandler(Problem.class)
  ResponseEntity<?> problem(Problem p) {
    return reply(p.status, p.code, m("message", p.getMessage()));
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MissingServletRequestParameterException.class,
    java.time.DateTimeException.class,
    NumberFormatException.class
  })
  ResponseEntity<?> invalid(Exception e) {
    return problem(Problem.bad("请求字段或日期格式"));
  }
}
