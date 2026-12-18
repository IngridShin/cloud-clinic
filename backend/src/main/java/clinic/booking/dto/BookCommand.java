package clinic.booking.dto;

import static clinic.common.Data.req;

import java.util.Map;

/** Input for one booking; the authenticated actor never comes from the request body. */
public record BookCommand(String patientId, String slotId) {
  public static BookCommand read(Map<String, Object> raw) {
    return new BookCommand(req(raw, "patientId", 48), req(raw, "slotId", 48));
  }
}
