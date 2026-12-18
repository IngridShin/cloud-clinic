package clinic.booking.entity;

/** Only ACTIVE rows consume capacity. Both terminal statuses are deliberately immutable. */
public enum AppointmentStatus {
  // 只有 ACTIVE 占号。CANCELLED 和 RESCHEDULED 是为回查保留的终态，不应删除历史记录。
  ACTIVE,
  CANCELLED,
  RESCHEDULED
}
