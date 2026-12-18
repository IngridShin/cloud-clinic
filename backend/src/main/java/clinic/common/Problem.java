package clinic.common;

/** 可以返回给客户端的业务错误。HTTP 状态描述错误类别，code 用于程序识别，消息用于向人解释。 */
public class Problem extends RuntimeException {
  public final int status;
  public final String code;

  public Problem(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public static Problem bad(String field) {
    return new Problem(400, "INVALID_FIELD", "请核对：" + field);
  }

  public static Problem denied() {
    return new Problem(403, "FORBIDDEN", "没有执行此操作的权限。");
  }

  public static Problem missing() {
    return new Problem(404, "NOT_FOUND", "未找到该记录。");
  }

  public static Problem conflict(String code, String message) {
    return new Problem(409, code, message);
  }
}
