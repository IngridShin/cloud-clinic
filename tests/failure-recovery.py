"""Inject deterministic persistence/delivery faults ONLY in a fresh transient MySQL DB. No production test switches."""

from smoke import *
from dbfixture import sql
import time

u = login("demo20")
admin = login("staff")
d = today(8)
sc = call(
    "/admin/schedules",
    "POST",
    {
        "doctorId": "d2",
        "campusId": "east",
        "date": d,
        "slots": [
            {
                "startsAt": d + "T11:00:00+08:00",
                "endsAt": d + "T11:30:00+08:00",
                "capacity": 1,
                "fee": 900,
            }
        ],
        "cancelCutoff": d + "T08:00:00+08:00",
        "rescheduleCutoff": d + "T08:00:00+08:00",
    },
    admin,
    expected=201,
)
tid = sc["slotIds"][0]
sql("CREATE TABLE qa_tripwire (n INT PRIMARY KEY); INSERT INTO qa_tripwire VALUES(1)")
sql(
    "CREATE TRIGGER qa_fail_inbox BEFORE INSERT ON inbox_message FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='simulated delivery failure'"
)
try:
    aid = call(
        "/appointments", "POST", {"patientId": "p20", "slotId": tid}, u, key(), 201
    )["appointmentId"]
    assert call("/appointments/" + aid, token=u)["status"] == "ACTIVE"
    for _ in range(70):
        seen = sql(
            "SELECT COUNT(*) FROM outbox_event WHERE ref_id='"
            + aid
            + "' AND done=0 AND attempts>=1 AND last_error='RETRY_DELIVERY'"
        )
        if seen == "1":
            break
        time.sleep(0.1)
    assert seen == "1"
finally:
    sql("DROP TRIGGER qa_fail_inbox")
for _ in range(100):
    matches = [
        x
        for x in call("/messages?size=100", token=u)["items"]
        if x["kind"] == "BOOKED" and x["refId"] == aid
    ]
    if matches:
        break
    time.sleep(0.1)
assert len(matches) == 1
mid = matches[0]["messageId"]
assert call("/messages/" + mid, "PATCH", {"read": True}, u)["read"] is True
print(
    "PASS NF05 outbox retry: simulated inbox write failed, booking remained active, same event subsequently delivered once."
)
h = call("/holds", "POST", {"appointmentId": aid, "targetSlotId": "s5"}, u, key(), 201)[
    "holdId"
]
before = slot("s5", "joint")["remaining"]
sql(
    "CREATE TRIGGER qa_fail_swap BEFORE INSERT ON appointment FOR EACH ROW INSERT INTO qa_tripwire(n) SELECT 1 WHERE NEW.source_id IS NOT NULL"
)
try:
    k = key()
    hs, doc = call("/holds/" + h + "/confirm", "POST", {}, u, k, None)
    assert (hs, doc["code"]) == (409, "WRITE_REJECTED"), (hs, doc)
    state = call("/operations/" + k, token=u)
    assert state["status"] == "FAILED" and state["errorCode"] == "WRITE_REJECTED"
    assert call("/appointments/" + aid, token=u)["status"] == "ACTIVE"
    assert call("/holds/" + h, token=u)["status"] == "FAILED"
    assert slot("s5", "joint")["remaining"] == before + 1
    assert sql("SELECT COUNT(*) FROM appointment WHERE source_id='" + aid + "'") == "0"
    assert (
        sql(
            "SELECT COUNT(*) FROM outbox_event WHERE event_type='HOLD_RELEASE' AND ref_id='"
            + h
            + "'"
        )
        == "1"
    )
finally:
    sql("DROP TRIGGER qa_fail_swap")
print(
    "PASS A06 database write rollback: both halves rolled back, operation marked definite failure, original survives, target released exactly once."
)
