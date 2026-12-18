"""Count independent DB connections in the booking service, not merely concurrent web requests."""

from smoke import *
from dbfixture import sql, args, env
import time, subprocess

admin = login("staff")
d = today(12)
slot = call(
    "/admin/schedules",
    "POST",
    {
        "doctorId": "d2",
        "campusId": "east",
        "date": d,
        "slots": [
            {
                "startsAt": d + "T09:00:00+08:00",
                "endsAt": d + "T09:30:00+08:00",
                "capacity": 1,
                "fee": 900,
            }
        ],
        "cancelCutoff": d + "T08:00:00+08:00",
        "rescheduleCutoff": d + "T08:00:00+08:00",
    },
    admin,
    expected=201,
)["slotIds"][0]
tokens = [login("demo%02d" % j) for j in range(1, 21)]
gate = subprocess.Popen(
    args(),
    env=env(),
    stdin=subprocess.PIPE,
    stdout=subprocess.PIPE,
    stderr=subprocess.PIPE,
    text=True,
    bufsize=1,
)


def send(line):
    gate.stdin.write(line + "\n")
    gate.stdin.flush()


send(
    "START TRANSACTION; SELECT id FROM slot WHERE id='"
    + slot
    + "' FOR UPDATE; SELECT 'READY';"
)
assert (
    gate.stdout.readline().strip() == slot and gate.stdout.readline().strip() == "READY"
)
bar = threading.Barrier(20)


def book(i):
    bar.wait(timeout=15)
    return call(
        "/appointments",
        "POST",
        {"patientId": "p%02d" % (i + 1), "slotId": slot},
        tokens[i],
        key(),
        None,
    )


with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
    jobs = [pool.submit(book, i) for i in range(20)]
    waiters = 0
    try:
        for _ in range(70):
            waiters = int(
                sql(
                    "SELECT COUNT(DISTINCT ID) FROM information_schema.processlist WHERE USER='clinic' AND ID<>CONNECTION_ID() AND LOWER(INFO) LIKE 'select id from slot where id=%for update%'"
                )
            )
            if waiters == 20:
                break
            time.sleep(0.06)
    finally:
        send("COMMIT;")
        gate.stdin.close()
        gate.wait(timeout=5)
    results = [j.result() for j in jobs]
assert waiters == 20, ("did not observe all independent SQL connections", waiters)
assert (
    sum(x[0] == 201 for x in results) == 1
    and sum(x[0] == 409 and x[1]["code"] == "SLOT_FULL" for x in results) == 19
)
assert (
    sql(
        "SELECT COUNT(*) FROM appointment WHERE slot_id='"
        + slot
        + "' AND status='ACTIVE'"
    )
    == "1"
)
print(
    "PASS 20 distinct MySQL connection IDs simultaneously waiting for the same slot row; 1 success, 19 full, SQL count 1."
)
