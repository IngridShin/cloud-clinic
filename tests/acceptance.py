"""A01–A16 business scenarios on a fresh MySQL 8 DB after smoke.py; run with local-mysql.sh."""

from smoke import *
from urllib.parse import urlencode
import time

U = {n: login("demo%02d" % n) for n in range(1, 15)}
admin = login("staff")
now = lambda: datetime.datetime.now(datetime.timezone.utc)


def stamp(day, timepart):
    return day + "T" + timepart + ":00+08:00"


def waitfor(fn):
    for _ in range(100):
        v = fn()
        if v:
            return v
        time.sleep(0.1)
    raise AssertionError("timed out: " + str(fn))


def test(name):
    print("PASS", name, flush=True)


def schedule(
    doc="d1",
    campus="east",
    delta=4,
    h="09:00",
    end="10:00",
    cap=4,
    override=None,
    cut=None,
):
    day = today(delta)
    return call(
        "/admin/schedules",
        "POST",
        {
            "doctorId": doc,
            "campusId": campus,
            "date": day,
            "slots": [
                {
                    "startsAt": stamp(day, h),
                    "endsAt": stamp(day, end),
                    "capacity": cap,
                    "fee": 1400,
                }
            ],
            "cancelCutoff": stamp(day, "07:00"),
            "rescheduleCutoff": cut or stamp(day, "07:00"),
            "guideOverride": override,
        },
        admin,
        expected=201,
    )


def patch(sc, **kw):
    v = call(
        "/admin/schedules/" + sc["scheduleId"],
        "PATCH",
        dict(kw, version=sc["version"]),
        admin,
    )
    sc["version"] = v["version"]
    return v


def update_dep(dep, sta, camp="east", guide="蓝厅｜提前10分钟｜咨询演示服务台"):
    return call(
        "/admin/departments/" + dep,
        "PUT",
        {
            "campusId": camp,
            "name": "全科门诊" if dep == "general" else "关节门诊",
            "limits": "",
            "guide": guide,
            "status": sta,
        },
        admin,
    )


def book(n, p, slot, k=None):
    return call(
        "/appointments", "POST", {"patientId": p, "slotId": slot}, U[n], k or key(), 201
    )["appointmentId"]


def hold(n, aid, slot):
    return call(
        "/holds", "POST", {"appointmentId": aid, "targetSlotId": slot}, U[n], key(), 201
    )


def confirm(n, h, k=None, expected=200):
    return call("/holds/" + h + "/confirm", "POST", {}, U[n], k or key(), expected)


def det(n, a):
    return call("/appointments/" + a, token=U[n])


def sub(n, p, sc, doc=None):
    day = today(4)
    return call(
        "/subscriptions",
        "POST",
        dict(
            patientId=p,
            departmentId="general",
            doctorId=doc or "",
            **{"from": day, "to": day, "period": "AM"}
        ),
        U[n],
        expected=201,
    )["subscriptionId"]


def subs(n, p):
    return {
        x["subscriptionId"]: x["status"]
        for x in call("/subscriptions?patientId=" + p, token=U[n])["items"]
    }


def msgs(n):
    return call("/messages?size=200", token=U[n])["items"]


def result(n, ref, kind):
    return [x for x in msgs(n) if x["refId"] == ref and x["kind"] == kind]


def remaining(sid, dep="general", delta=4):
    rows = call(
        "/slots?departmentId=" + dep + "&from=" + today(delta) + "&to=" + today(delta)
    )["items"]
    return next(x["remaining"] for x in rows if x["slotId"] == sid)


def grant(proxy, owner):
    sc = ["BOOK", "READ", "RESCHEDULE", "CANCEL", "SUBSCRIBE"]
    e = (now() + datetime.timedelta(days=2)).replace(microsecond=0).isoformat()
    rq = call(
        "/grant-requests",
        "POST",
        {"patientId": "p%02d" % owner, "scope": sc, "expiresAt": e},
        U[proxy],
        expected=201,
    )["applicationId"]
    form = {"applicationId": rq, "scope": sc, "expiresAt": e}
    assert any(
        x["applicationId"] == rq and x["applicant"]
        for x in call("/grant-requests?status=PENDING", token=U[owner])["items"]
    )
    assert all(
        x["applicationId"] != rq
        for x in call("/grant-requests?status=PENDING", token=U[14])["items"]
    )
    call("/grants", "POST", form, U[14], expected=403)
    call(
        "/appointments",
        "POST",
        {"slotId": "s1", "patientId": "p%02d" % owner},
        U[proxy],
        key(),
        403,
    )
    gid = call("/grants", "POST", form, U[owner])["grantId"]
    assert call("/grants", "POST", form, U[owner])["grantId"] == gid
    call("/patients", "POST", {"grantId": gid}, U[proxy])
    assert any(
        x["patientId"] == "p%02d" % owner
        for x in call("/patients", token=U[proxy])["items"]
    )
    return gid, form


x = call("/triage", "POST", {"tags": ["复诊"]})
assert x["items"][0]["matched"] and x["version"]
assert call("/triage", "POST", {"text": "不存在标签"})["fallback"]
q = urlencode({"doctorIds": ["d1", "d2"], "from": today(0), "to": today(8)}, doseq=True)
assert len(call("/comparisons?" + q)["items"]) == 2
call(
    "/admin/rules",
    "POST",
    {"departmentId": "general", "tags": ["示教"], "reason": "虚构规则"},
    U[1],
    expected=403,
)
dr = call(
    "/admin/rules",
    "POST",
    {"departmentId": "general", "tags": ["示教"], "reason": "虚构规则"},
    admin,
    expected=201,
)
assert not call("/triage", "POST", {"text": "示教"})["items"]
call(
    "/admin/rules/" + dr["ruleId"] + "/publish",
    "POST",
    {"version": dr["version"]},
    admin,
)
assert call("/triage", "POST", {"text": "示教"})["items"]
test("A01 rule version, fallback, same-department comparison; staff-only publish")
one = schedule(doc="d2", cap=1)
sid = one["slotIds"][0]
b1 = book(5, "p05", sid)
other = schedule(doc="d2", delta=5, cap=4)
query = {
    "slotId": sid,
    "departmentId": "general",
    "doctorId": "d2",
    "campusId": "east",
    "period": "AM",
    "from": today(4),
    "to": today(4),
    "feeMax": 1400,
    "relax": "date",
}
alts = call("/alternatives?" + urlencode(query))
assert other["slotIds"][0] in {x["slotId"] for x in alts["items"]}
assert all(x["doctorId"] == "d2" and x["campusId"] == "east" for x in alts["items"])
assert any(any(c["field"] == "date" for c in z["changes"]) for z in alts["reasons"])
test("A02 alternatives identify changed dates and keep other filters")
s6 = sub(6, "p06", one, "d2")
s7 = sub(7, "p07", one, "d2")
assert remaining(sid) == 0
call("/appointments/" + b1 + "/cancel", "POST", {}, U[5], key())
waitfor(lambda: result(6, sid, "SLOT_AVAILABLE") and result(7, sid, "SLOT_AVAILABLE"))
assert len(result(6, sid, "SLOT_AVAILABLE")) == 1
book(6, "p06", sid)
assert (
    remaining(sid) == 0
    and subs(7, "p07")[s7] == "WAITING"
    and subs(6, "p06")[s6] == "SATISFIED"
)
test(
    "A03/A12 non-reserving subscription, single notification, patient-specific fulfillment"
)
g, form = grant(2, 1)
test(
    "A14 pending list isolated, no preapproval access, duplicate approval reuses grant"
)
k = key()
aid = book(2, "p01", "s1", k)
assert book(2, "p01", "s1", k) == aid
waitfor(lambda: result(1, aid, "BOOKED") and result(2, aid, "BOOKED"))
assert len(result(1, aid, "BOOKED")) == len(result(2, aid, "BOOKED")) == 1
assert call("/operations/" + k, token=U[2])["resultId"] == aid
test("A04/A07 proxy booking and lost-response recovery, two distinct recipients")
before = slot("s2")["remaining"]
h = hold(2, aid, "s2")["holdId"]
assert det(2, aid)["activeHold"]["allowedActions"] == ["CONFIRM", "ABANDON"] and det(
    1, aid
)["activeHold"]["allowedActions"] == ["ABANDON"]
confirm(1, h, expected=403)
call("/appointments/" + aid, token=U[3], expected=403)
call("/holds/" + h, "DELETE", token=U[1])
call("/holds/" + h, "DELETE", token=U[1])
assert det(1, aid)["activeHold"] is None and slot("s2")["remaining"] == before
test("A16/A06 refresh, owner-only abandonment of proxy hold, repeated release safe")
h = hold(2, aid, "s2")["holdId"]
call("/grants/" + g, "DELETE", token=U[1])
assert call("/grants", "POST", form, U[1])["status"] == "REVOKED"
call("/appointments/" + aid, token=U[2], expected=403)
call("/operations/" + k, token=U[2], expected=403)
confirm(2, h, expected=403)
assert det(1, aid)["status"] == "ACTIVE" and slot("s2")["remaining"] == before
test("A11 revoked proxy cannot view/confirm; failed hold restored exactly once")
h = hold(1, aid, "s2")["holdId"]
k = key()
success = confirm(1, h, k)
nid = success["newId"]
assert (
    success["oldId"] == aid
    and det(1, nid)["sourceId"] == aid
    and det(1, aid)["status"] == "RESCHEDULED"
)
assert call("/operations/" + k, token=U[1])["newId"] == nid
for _ in range(10):
    assert confirm(1, h, k) == success
call("/appointments/" + aid + "/cancel", "POST", {}, U[1], key(), 409)
test(
    "A05/A09 atomic swap; lost confirm response and ten replays return original new ID"
)
# Even a newly reauthorized proxy cannot see a fresh booking the patient made personally.
g2, _ = grant(2, 1)
call("/appointments/" + nid, token=U[2], expected=403)
assert all(
    x["appointmentId"] != nid
    for x in call("/appointments?patientId=p01", token=U[2])["items"]
)
test("A11 record creator changes on a patient-confirmed reschedule")
sc = schedule(cap=4, override="专用报到点B｜提前15分钟｜咨询B")
bid = book(8, "p08", sc["slotIds"][0])
bid2 = book(9, "p09", sc["slotIds"][0])
call(
    "/admin/schedules/" + sc["scheduleId"],
    "PATCH",
    {"version": sc["version"], "slotId": sc["slotIds"][0], "capacity": 1},
    admin,
    expected=409,
)
east = book(10, "p10", "s1")
west = book(10, "p10", "s4")
w = det(10, west)["guide"]
update_dep("general", "ACTIVE", guide="新报到点C｜提前5分钟｜咨询C")
assert (
    "新报到点C" in det(10, east)["guide"]
    and "专用报到点B" in det(8, bid)["guide"]
    and det(10, west)["guide"] == w
)
patch(sc, guideOverride=None)
assert "新报到点C" in det(8, bid)["guide"]
test(
    "A08/A13 capacity floor, latest campus/department default, override and null clear"
)
hj = hold(10, east, "s5")["holdId"]
oldjoint = book(11, "p11", "s5")
update_dep("joint", "INACTIVE")
assert not sl("joint")
call("/appointments", "POST", {"patientId": "p09", "slotId": "s5"}, U[9], key(), 409)
call("/holds", "POST", {"appointmentId": bid2, "targetSlotId": "s5"}, U[9], key(), 409)
fail = confirm(10, hj, expected=None)
assert (fail[0], fail[1]["code"]) == (409, "DEPARTMENT_INACTIVE")
assert (
    det(10, east)["status"] == "ACTIVE"
    and det(10, east)["activeHold"] is None
    and det(11, oldjoint)["status"] == "ACTIVE"
)
out = hold(11, oldjoint, sc["slotIds"][0])["holdId"]
assert confirm(11, out)["newId"]
update_dep("joint", "ACTIVE")
test("A15 all incoming occupation blocked, original survives and may reschedule out")
cut = (now() + datetime.timedelta(seconds=5)).isoformat()
soon = schedule(doc="d3", delta=6, cap=3, cut=cut)
xo = book(12, "p12", soon["slotIds"][0])
xh = hold(12, xo, "s5")["holdId"]
before = slot("s5", "joint")["remaining"]
waitfor(lambda: call("/holds/" + xh, token=U[12])["status"] == "EXPIRED")
confirm(12, xh, expected=410)
assert (
    det(12, xo)["status"] == "ACTIVE" and slot("s5", "joint")["remaining"] == before + 1
)
alt = book(13, "p13", "s5")
hh = hold(13, alt, other["slotIds"][0])["holdId"]
bar = threading.Barrier(2)


def race(j):
    bar.wait()
    return (
        confirm(13, hh, expected=None)
        if j == 0
        else call("/holds/" + hh, "DELETE", token=U[13], expected=None)
    )


with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
    r = list(ex.map(race, range(2)))
state = call("/holds/" + hh, token=U[13])["status"]
assert state in ("CONFIRMED", "ABANDONED") and (
    (state == "CONFIRMED") == (det(13, alt)["status"] == "RESCHEDULED")
)
test(
    "A06/A10 cutoff expiry preserves original; racing confirm/abandon produces one terminal outcome"
)
print(
    "All functional acceptance groups passed. Actual server and MySQL, not an in-memory mock."
)
