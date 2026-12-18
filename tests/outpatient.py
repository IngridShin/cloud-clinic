"""Current A19–A28 and additional edge cases: real ordinary API requests on a disposable seeded MySQL. No real data."""

import concurrent.futures
from datetime import datetime, timezone, timedelta
import os
import threading

from dbfixture import sql
from smoke import call, key, login, today

assert os.getenv("CLINIC_DISPOSABLE") == "1"
roles = {
    r: login(r)
    for r in (
        "cashier",
        "doctor",
        "doctor2",
        "exam",
        "lab",
        "procedure",
        "pharmacy",
        "staff",
        "demo16",
        "demo17",
        "admission",
        "admission2",
    )
}
pre = "/outpatient"


def req(role, path, method="GET", data=None, expected=200):
    return call(pre + path, method, data, roles[role], expected=expected)


def reg(a, p="p16", expected=200):
    return req(
        "cashier",
        "/registrations",
        "POST",
        {"appointmentId": a, "patientId": p},
        expected,
    )


def book(slot="s1", role="demo16"):
    return call(
        "/appointments",
        "POST",
        {"patientId": "p" + role[-2:], "slotId": slot},
        roles[role],
        key(),
        201,
    )["appointmentId"]


# 并发屏障让两个客户端从同一时刻开始，不靠偶然的执行顺序；随后同时核对返回编号和数据库行数。
def both(fn1, fn2):
    gate = threading.Barrier(2)

    def go(fn):
        gate.wait(timeout=10)
        return fn()

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        fs = [ex.submit(go, fn) for fn in (fn1, fn2)]
        return [f.result() for f in fs]


def issue(v, kind, title, intent=None, status=200):
    args = {"kind": kind, "title": title, "intentKey": intent or key()}
    if kind == "RX":
        args.update(rx)
    return req("doctor", f"/visits/{v}/orders", "POST", args, status)


def current(v):
    return req("doctor", "/visits/" + v)


rx = {"drug": "虚构药甲", "spec": "教学包装S", "quantity": 2}
metrics = [
    {"code": "IDX_A", "value": "1.25", "unit": "U-A"},
    {"code": "IDX_B", "value": "2", "unit": "U-B"},
]


def done(r, o, res, expected=200, **override):
    values = {"result": res, "patientId": "p16", "visitId": vid}
    if r == "pharmacy":
        values.update(rx)
    if r == "lab":
        values["metrics"] = metrics
    return req(
        r, "/orders/" + o + "/fulfillment", "PUT", {**values, **override}, expected
    )


def getkey(x):
    return x["visitId"]


# 这组用实际的模拟预约号验证登记，不手造一条门诊记录；这样才能发现线上退改与到院登记间的冲突。
aid = book()
# 即便代理人持有确实有效的预约授权，也不能借此获取院内处置或入院访问权。
expiry = (datetime.now(timezone.utc) + timedelta(days=2)).isoformat()
assert (
    call(
        "/grants",
        "POST",
        {"proxyId": "u17", "scope": ["READ", "BOOK"], "expiresAt": expiry},
        roles["demo16"],
    )["status"]
    == "ACTIVE"
)
card = req(
    "cashier",
    "/registrations/preview",
    "POST",
    {"appointmentId": aid, "patientId": "p16"},
)
assert (
    card["campus"] == "东院区"
    and card["doctor"] == "林医生"
    and card["startsAt"]
    and card["feeCents"] == 1500
)
req(
    "cashier",
    "/registrations/preview",
    "POST",
    {"appointmentId": aid, "patientId": "p17"},
    409,
)
req(
    "cashier",
    "/registrations",
    "POST",
    {"appointmentId": aid, "patientId": "p16", "expectedFeeCents": 999},
    409,
)
reg(aid, "p17", 409)
assert sql("select count(*) from op_visit") == "0"
holds = call(
    "/holds",
    "POST",
    {"appointmentId": aid, "targetSlotId": "s2"},
    roles["demo16"],
    key(),
    201,
)
reg(aid, expected=409)
assert sql("select count(*) from op_visit") == "0"
assert call("/holds/" + holds["holdId"], token=roles["demo16"])["status"] == "PENDING"
call("/holds/" + holds["holdId"], "DELETE", token=roles["demo16"])
reg1, reg2 = both(lambda: reg(aid), lambda: reg(aid))
vid = getkey(reg1)
assert vid == getkey(reg2) and reg1["state"] == "REGISTERED"
url = "/visits/" + vid
assert not req("doctor", "/queue?q=" + vid)["items"]
req("doctor", url, expected=404)
# 隔离测试库模拟登记后价目变化：收费必须按登记时快照，不取后来的当前价。
sql("update slot set fee=1900 where id='s1'")
r1, r2 = both(
    lambda: req("cashier", url + "/charge", "POST", {}),
    lambda: req("cashier", url + "/charge", "POST", {}),
)
assert r1["receiptId"] == r2["receiptId"] and r1["amountCents"] == 1500
assert (
    sql("select count(*) from op_charge") == "1"
    and sql("select count(*) from op_visit") == "1"
)
print(
    "PASS A19: online booking -> verify actual person -> concurrent register and charge: one visit, one simulated receipt; unpaid visit not visible to doctor.",
    flush=True,
)
req("doctor2", url, expected=404)
assert req("doctor2", "/queue?q=" + vid)["items"] == []
req("exam", url, expected=403)
assert req("doctor", "/queue?q=" + aid)["items"][0]["visitId"] == vid
assert "chart" not in req("cashier", url) and "orders" not in req("cashier", url)
issue(vid, "EXAM", "虚构检查", status=409)
req("doctor", url + "/chart", "PUT", {"chart": "仅用于测试的虚构门诊记录"})
req("doctor", url + "/transfer", "POST", {"reason": "虚构理由"}, 400)
assert sql("select count(*) from transfer_request") == "0"
transfer = {"targetDept": "general", "reason": "课堂演示转诊"}
tr1, tr2 = both(
    lambda: req("doctor", url + "/transfer", "POST", transfer),
    lambda: req("doctor", url + "/transfer", "POST", transfer),
)
rid = tr1["requestId"]
assert (
    tr2["requestId"] == rid and tr1["state"] == "PENDING" and tr1["admissionId"] is None
)
assert req("doctor", "/transfers?q=" + vid)["items"][0]["requestId"] == rid
req("doctor", url + "/transfer", "POST", {**transfer, "reason": "另一申请"}, 409)
assert (
    req("doctor2", "/transfers?q=" + rid)["items"] == []
    and req("admission2", "/transfers?q=" + rid)["items"] == []
)
req("demo16", "/transfers?q=" + rid, expected=403)
req("demo17", "/transfers?q=" + rid, expected=403)
req("doctor2", url + "/transfer", "POST", transfer, 404)
ar = "/transfers/" + rid + "/admit"
ab = {"patientId": "p16", "targetDept": "general"}
req("admission2", ar, "POST", ab, 404)
req("doctor", ar, "POST", ab, 403)
req("admission", ar, "POST", {**ab, "patientId": "p17"}, 409)
req("admission", ar, "POST", {**ab, "targetDept": "joint"}, 409)
assert req("admission", "/transfers?q=" + rid)["items"][0]["state"] == "PENDING"
print(
    "PASS A26: missing/inconsistent/duplicate referrals, original visit recovery and doctor/campus scopes; only one pending request.",
    flush=True,
)
orders = {}
# 以下断言把两件事分开：执行岗回填自己的结果、接诊医生标记已阅。还检查错误岗位不能代其提交。
for kind, who in [("EXAM", "exam"), ("LAB", "lab")]:
    k = key()
    title = "虚构" + kind
    r = issue(vid, kind, title, k)
    o = next(o for o in r["orders"] if o["kind"] == kind)
    orders[kind] = o["orderId"]
    assert len(issue(vid, kind, title, k)["orders"]) == len(r["orders"])
    issue(vid, kind, title + "2", k, 409)
    assert req(who, "/queue?q=" + vid)["items"][0]["orderId"] == o["orderId"]
    req("doctor", url + "/orders/" + o["orderId"] + "/review", "POST", {}, 409)
    done("lab" if who == "exam" else "exam", o["orderId"], "不同岗位", 404)
    if who == "lab":
        for invalid in (
            metrics[:1],
            [{**metrics[0], "unit": "bad"}, metrics[1]],
            [{**metrics[0], "value": "bad"}, metrics[1]],
            [metrics[0], metrics[0]],
        ):
            denied = done(who, o["orderId"], title + "结果", 400, metrics=invalid)
            if len(invalid) == 1:
                assert "IDX_B" in denied["message"]
        done(who, o["orderId"], title + "结果", 409, visitId="v-other")
        assert sql("select count(*) from lab_value") == "0"
    first, again = both(
        lambda: done(who, o["orderId"], title + "结果"),
        lambda: done(who, o["orderId"], title + "结果"),
    )
    assert first["doneAt"] == again["doneAt"] and first["result"] == title + "结果"
    done(who, o["orderId"], "不同结果", 409)
    req("doctor", url + "/close", "POST", {}, 409)
    req("doctor", url + "/orders/" + o["orderId"] + "/review", "POST", {})
assert req("doctor", "/queue?q=" + orders["LAB"])["items"][0]["visitId"] == vid
r = current(vid)
assert {o["result"] for o in r["orders"]} == {"虚构EXAM结果", "虚构LAB结果"}
assert all(
    o["visitId"] == vid and o["reviewedAt"] and o["reviewedBy"] == "op-doctor"
    for o in r["orders"]
)
print(
    "PASS A20 + legacy independent exam/lab persisted, signed cross-role results and doctor review; wrong-role execution excluded, repeated returns do not alter original.",
    flush=True,
)
for kind, who in [("PROCEDURE", "procedure"), ("RX", "pharmacy")]:
    title = "虚构" + kind
    o = next(o for o in issue(vid, kind, title)["orders"] if o["kind"] == kind)
    done("pharmacy" if who == "procedure" else "procedure", o["orderId"], "跨岗", 404)
    assert o["orderId"] in req("doctor", url + "/close", "POST", {}, 409)["message"]
    if who == "procedure":
        done("demo17", o["orderId"], "已授权预约的代办人仍不能执行院内处置", 403)
        both(
            lambda: done(who, o["orderId"], "已做模拟登记"),
            lambda: done(who, o["orderId"], "已做模拟登记"),
        )
        audits = req("staff", "/audit?ref=" + o["orderId"])["items"]
        assert any(
            x["role"] == "PATIENT"
            and x["account"] == "u17"
            and x["outcome"] == "REJECT"
            for x in audits
        )
        assert any(
            x["role"] == "PROCEDURE" and x["outcome"] == "SUCCESS" for x in audits
        )
        req("demo16", "/audit?ref=" + o["orderId"], expected=403)
    else:
        for mismatch in (
            {"quantity": 4},
            {"spec": "不同规格"},
            {"drug": "另一种虚构药"},
            {"patientId": "p17"},
        ):
            done(who, o["orderId"], "已做模拟登记", 409, **mismatch)
        assert sql("select count(*) from rx_dispensing") == "0"
        both(
            lambda: done(who, o["orderId"], "已做模拟登记"),
            lambda: done(who, o["orderId"], "已做模拟登记"),
        )
        assert req(who, "/queue?q=" + o["orderId"])["items"][0]["dispensedItem"] == {
            **rx,
            "patientId": "p16",
        }
closed = req("doctor", url + "/close", "POST", {})
assert closed["state"] == "CLOSED" and current(vid)["closedAt"] == closed["closedAt"]
assert (
    len(req("doctor", "/queue?q=" + aid)["items"]) == 1 and len(closed["orders"]) == 4
)
assert sql("select count(*) from op_fulfillment") == "4"
issue(vid, "RX", "不得新增", status=409)
gate5 = threading.Barrier(5)


def register_same(_):
    gate5.wait(timeout=10)
    return req("admission", ar, "POST", ab)


with concurrent.futures.ThreadPoolExecutor(max_workers=5) as exe:
    admitted = list(exe.map(register_same, range(5)))
assert len({r["admissionId"] for r in admitted}) == 1
n1, n2 = admitted[:2]
assert (
    n1["admissionId"] == n2["admissionId"]
    and n1["registeredBy"] == "op-admission"
    and n1["registeredAt"]
)
for role in ("admission", "doctor"):
    for q in (rid, vid):
        result = req(role, "/transfers?q=" + q)["items"][0]
        assert (
            result["state"] == "ADMITTED" and result["admissionId"] == n1["admissionId"]
        )
assert (
    current(vid)["closedAt"] == closed["closedAt"]
    and req("doctor", url + "/transfer", "POST", transfer)["requestId"] == rid
)
assert sql("select count(*) from admission") == "1"
trail = req("staff", "/audit?ref=" + vid)["items"]
assert any(
    x["action"] == "EXECUTE" and x["ref"] == orders["LAB"] and x["outcome"] == "SUCCESS"
    for x in trail
)
assert any(
    x["action"] == "ADMIT" and x["ref"] == rid and x["outcome"] == "REJECT"
    for x in trail
)
print(
    "PASS A27-A28: pending application survives outpatient close, incorrect identity rejected, concurrent register returns one admission ID, both actors recover without modifying original visit.",
    flush=True,
)
sql(
    "update slot set fee=1000 where id='s2'"
)  # 独立空库中准备第二笔10元的模拟号源，业务操作仍由API完成。
# Zero-order route is independently valid: no forced tests or prescriptions.
other = book("s2")
v2 = reg(other)["visitId"]
url2 = "/visits/" + v2
req("cashier", url2 + "/charge", "POST", {})
req("doctor", url2 + "/chart", "PUT", {"chart": "无需开单的虚构场景"})
assert req("doctor", url2 + "/close", "POST", {})["state"] == "CLOSED"
for booking, visit, expected_orders in [(aid, vid, 4), (other, v2, 0)]:
    found = req("doctor", "/queue?q=" + booking)["items"]
    assert len(found) == 1 and found[0]["visitId"] == visit
    assert len(current(visit)["orders"]) == expected_orders
req("doctor", url2 + "/transfer", "POST", transfer, 409)  # 结诊后不可发起全新的申请
daily = req("cashier", "/reconciliation?campus=east&day=" + today())
assert (
    daily["visits"],
    daily["receipts"],
    daily["amountCents"],
    daily["completedOrders"],
) == (2, 2, 2500, 4), daily
assert req("staff", "/reconciliation?campus=west&day=" + today())["visits"] == 0
req("demo16", "/reconciliation?campus=east&day=" + today(), expected=403)
assert (
    sql("select count(*) from op_visit") == "2"
    and sql("select concat(count(*),':',sum(amount_cents)) from op_charge") == "2:2500"
    and sql("select count(*) from op_fulfillment") == "4"
)
assert len(next(o for o in closed["orders"] if o["kind"] == "LAB")["metrics"]) == 2
print(
    "PASS A21–A25: structured lab result values and units, rejects mismatch or cross-visit; physician review; procedure replay and audit; RX identity/item/spec/qty checked against signed RX; two independent booking-to-visit traces, two receipts, 25.00 yuan, four completed orders; zero-record and denied queries distinguished.",
    flush=True,
)
print(
    "PASS legacy integration: signed treatment/prescription only, traced execution and dispensing, completed chart survives requery; zero-order branch can also close.",
    flush=True,
)
for r in ("demo16", "staff"):
    req(r, "/queue", expected=403)
    req(r, "/registrations", "POST", {"appointmentId": aid, "patientId": "p16"}, 403)
req("cashier", url + "/chart", "PUT", {"chart": "不允许"}, 403)
req("pharmacy", "/orders/o-absent/fulfillment", "PUT", {"result": "无处方"}, 404)
for r in ("cashier", "doctor", "exam", "pharmacy"):
    call("/patients", token=roles[r], expected=403)
call("/appointments/" + aid + "/cancel", "POST", {}, roles["demo16"], key(), 409)
call(
    "/holds",
    "POST",
    {"appointmentId": aid, "targetSlotId": "s4"},
    roles["demo16"],
    key(),
    409,
)
assert call("/appointments/" + aid, token=roles["demo16"])["checkedIn"] is True
cancelled = book("s4")
call("/appointments/" + cancelled + "/cancel", "POST", {}, roles["demo16"], key())
reg(cancelled, expected=409)
old = book("s4")
h = call(
    "/holds",
    "POST",
    {"appointmentId": old, "targetSlotId": "s5"},
    roles["demo16"],
    key(),
    201,
)
call("/holds/" + h["holdId"] + "/confirm", "POST", {}, roles["demo16"], key())
reg(old, expected=409)
# 最后让窗口登记与患者退号竞争；无论哪个先成功，不能出现既已退号、又多出一次登记的状态。
# Compete register and cancellation on a new booking; exactly one business mutation wins.
race = book("s4", "demo17")
regResp, cancelResp = both(
    lambda: reg(race, "p17", None),
    lambda: call(
        "/appointments/" + race + "/cancel", "POST", {}, roles["demo17"], key(), None
    ),
)
assert sorted([regResp[0], cancelResp[0]]) == [200, 409]
val = call("/appointments/" + race, token=roles["demo17"])
assert (
    (val["checkedIn"] and val["status"] == "ACTIVE")
    if regResp[0] == 200
    else (not val["checkedIn"] and val["status"] == "CANCELLED")
)
assert (
    sql(
        "select count(*) from op_visit v join appointment a on a.id=v.appointment_id where a.status<>'ACTIVE'"
    )
    == "0"
)
print(
    "PASS additional boundaries: cancelled/rescheduled old bookings and cross-role requests rejected; no online cancel/hold after arrival; live hold excludes arrival, register/cancel race has one legal winner.",
    flush=True,
)
