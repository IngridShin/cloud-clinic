package clinic.booking.entity;

/** Only ACTIVE rows consume capacity. Both terminal statuses are deliberately immutable. */
public enum AppointmentStatus {
  ACTIVE,
  CANCELLED,
  RESCHEDULED
}
