package clinic.booking.dto;

import static clinic.common.Data.req;

import java.util.Map;

/** Input for one booking; the authenticated actor never comes from the request body. */
public record BookCommand(String patientId, String slotId) {
  /** 把不定形的请求字段转换为固定的两项输入；这里检查格式，余号和授权由业务服务核验。 */
  public static BookCommand read(Map<String, Object> raw) {
    return new BookCommand(req(raw, "patientId", 48), req(raw, "slotId", 48));
  }
}
