"""Race HTTP confirmation with expiration; expired holds must never steal the old appointment."""

from smoke import *
import time

admin = login("staff")


def scenario(n, lead, slotStart):
    user = login("demo%02d" % n)
    d = today(9)
    now = lambda: datetime.datetime.now(datetime.timezone.utc)
    deadline = (now() + datetime.timedelta(seconds=4)).replace(microsecond=250000)
    start = f"{d}T{slotStart:02d}:00:00+08:00"
    end = f"{d}T{slotStart:02d}:30:00+08:00"
    sc = call(
        "/admin/schedules",
        "POST",
        dict(
            doctorId="d3",
            campusId="east",
            date=d,
            slots=[dict(startsAt=start, endsAt=end, capacity=2, fee=500)],
            cancelCutoff=start,
            rescheduleCutoff=deadline.isoformat(),
        ),
        admin,
        expected=201,
    )
    aid = call(
        "/appointments",
        "POST",
        dict(patientId="p%02d" % n, slotId=sc["slotIds"][0]),
        user,
        key(),
        201,
    )["appointmentId"]
    h = call(
        "/holds", "POST", dict(appointmentId=aid, targetSlotId="s4"), user, key(), 201
    )["holdId"]
    before = slot("s4")["remaining"]
    k = key()
    time.sleep(max(0, (deadline - now()).total_seconds() + lead))

    def confirm(j):
        return call("/holds/" + h + "/confirm", "POST", {}, user, k, None)

    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as ex:
        results = list(ex.map(confirm, range(6)))
    time.sleep(max(0, (deadline - now()).total_seconds()) + 1.5)
    original = call("/appointments/" + aid, token=user)
    hold = call("/holds/" + h, token=user)
    state = hold["status"]
    if state == "CONFIRMED":
        assert all(
            x[0] == 200 and x[1]["data"] == results[0][1]["data"] for x in results
        )
        assert original["status"] == "RESCHEDULED" and slot("s4")["remaining"] == before
        call("/appointments/" + aid + "/cancel", "POST", {}, user, key(), 409)
        call(
            "/appointments/" + results[0][1]["data"]["newId"] + "/cancel",
            "POST",
            {},
            user,
            key(),
        )
    else:
        assert (
            state == "EXPIRED"
            and original["status"] == "ACTIVE"
            and all(x[0] == 410 for x in results)
            and slot("s4")["remaining"] == before + 1
        )
    return state


assert scenario(16, -1.0, 9) == "CONFIRMED"
assert scenario(17, 0.2, 10) == "EXPIRED"
print(
    "PASS A10: overlapping repeated confirmations + scheduled cleanup, both orderings around actual server cutoff; original/target occupancy checked."
)
