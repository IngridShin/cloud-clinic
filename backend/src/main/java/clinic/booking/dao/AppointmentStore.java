package clinic.booking.dao;

import clinic.booking.entity.AppointmentStatus;
import clinic.common.Data;
import java.util.Map;
import org.springframework.stereotype.Repository;

/**
 * Called inside the booking transaction. The source reservation changes together with the new one
 * and its event.
 */
@Repository
public class AppointmentStore {
  private final Data data;

  public AppointmentStore(Data data) {
    this.data = data;
  }

  public Map<String, Object> find(String id, boolean lock) {
    return data.one("select * from appointment where id=?" + (lock ? " for update" : ""), id);
  }

  public void insertActive(String id, String patient, String actor, String slot, String source) {
    data.db.update(
        "insert into appointment(id,patient_id,actor_id,slot_id,status,source_id)"
            + " values(?,?,?,?,'ACTIVE',?)",
        id,
        patient,
        actor,
        slot,
        source);
  }

  public void finish(String id, AppointmentStatus terminal) {
    if (terminal == AppointmentStatus.ACTIVE) throw new IllegalArgumentException("not terminal");
    int n =
        data.db.update(
            "update appointment set status=? where id=? and status='ACTIVE'", terminal.name(), id);
    if (n != 1) throw new IllegalStateException("locked appointment changed unexpectedly");
  }
}
