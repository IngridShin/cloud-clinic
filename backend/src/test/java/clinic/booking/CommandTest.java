package clinic.booking;

import static org.junit.jupiter.api.Assertions.*;

import clinic.booking.dto.BookCommand;
import clinic.common.Data;
import clinic.common.Problem;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;

/** 不依赖数据库的边界测试：输入中指定“操作者”无效、时区必须明确、请求字段的排列不改变操作指纹。 */
class CommandTest {
  @Test
  void externalActorFieldCannotReplaceTheAuthenticatedUser() {
    var c = BookCommand.read(Map.of("patientId", "p01", "slotId", "s1", "actorId", "unused"));
    assertEquals(new BookCommand("p01", "s1"), c);
  }

  @Test
  void blankPatientIsRejected() {
    assertThrows(Problem.class, () -> BookCommand.read(Map.of("patientId", " ", "slotId", "s1")));
  }

  @Test
  void timeZoneIsExplicit() {
    assertEquals(
        LocalDateTime.parse("2026-12-23T01:30:00"), Data.parseTime("2026-12-23T09:30:00+08:00"));
  }

  @Test
  void idempotencyIgnoresMapOrderButKeepsIntent() {
    var x = new LinkedHashMap<String, Object>();
    x.put("slotId", "s1");
    x.put("patientId", "p01");
    var y = new LinkedHashMap<String, Object>();
    y.put("patientId", "p01");
    y.put("slotId", "s1");
    assertEquals(Operations.norm(x), Operations.norm(y));
    assertNotEquals(
        Operations.norm(x), Operations.norm(Map.of("patientId", "p02", "slotId", "s1")));
  }
}
