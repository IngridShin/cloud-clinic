"""Black-box smoke + contention checks against an isolated, freshly seeded REAL MySQL 8 instance."""

import concurrent.futures, datetime, json, os, urllib.request, urllib.error, uuid, threading

base = os.environ.get("CLINIC_BASE", "http://127.0.0.1:18080") + "/api/v1"
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def call(path, method="GET", data=None, token=None, key=None, expected=200):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if key:
        h["Idempotency-Key"] = key
    req = urllib.request.Request(
        base + path,
        data=json.dumps(data).encode() if data is not None else None,
        headers=h,
        method=method,
    )
    try:
        r = opener.open(req, timeout=20)
    except urllib.error.HTTPError as e:
        r = e
    raw = r.read().decode()
    doc = json.loads(raw)
    if expected is not None:
        assert r.status == expected, (path, r.status, doc)
    assert doc.get("requestId") and "code" in doc and "data" in doc
    return (r.status, doc) if expected is None else doc["data"]


def login(name):
    return call(
        "/sessions",
        "POST",
        {"account": name, "password": os.environ["CLINIC_DEMO_PASSWORD"]},
    )["token"]


def key():
    return str(uuid.uuid4())


def today(n=0):
    return (
        datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date()
        + datetime.timedelta(days=n)
    ).isoformat()


def sl(dept="general"):
    return call("/slots?departmentId=" + dept + "&from=" + today() + "&to=" + today(7))[
        "items"
    ]


def slot(i, dep="general"):
    return next(x for x in sl(dep) if x["slotId"] == i)


def run():
    t = login("demo01")
    p = call("/patients", token=t)["items"][0]["patientId"]
    assert p == "p01"
    count = slot("s1")["remaining"]
    k = key()
    body = {"patientId": p, "slotId": "s1"}
    a = call("/appointments", "POST", body, t, k, 201)
    aid = a["appointmentId"]
    assert slot("s1")["remaining"] == count - 1
    assert call("/appointments", "POST", body, t, k, 201)["appointmentId"] == aid
    assert call("/operations/" + k, token=t)["resultId"] == aid
    status, err = call("/appointments", "POST", dict(body, slotId="s2"), t, k, None)
    assert (status, err["code"]) == (409, "KEY_CONFLICT")
    d = call("/appointments/" + aid, token=t)
    assert d["activeHold"] is None and "报到" in d["guide"]
    call("/appointments/" + aid, token=login("demo02"), expected=403)
    c = key()
    for _ in range(10):
        assert (
            call("/appointments/" + aid + "/cancel", "POST", {}, t, c)["status"]
            == "CANCELLED"
        )
    assert slot("s1")["remaining"] == count
    result = call("/appointments?patientId=p01", token=t)["items"]
    assert [x["appointmentId"] for x in result].count(aid) == 1
    print(
        "PASS login → query → book → check-in card → cancel → capacity restored; same-key recovery/replay and restricted ownership"
    )
    tokens = [login("demo%02d" % i) for i in range(1, 21)]
    barrier = threading.Barrier(20)

    def contender(i):
        barrier.wait(timeout=15)
        return call(
            "/appointments",
            "POST",
            {"patientId": "p%02d" % (i + 1), "slotId": "s3"},
            tokens[i],
            key(),
            None,
        )

    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as ex:
        rr = list(ex.map(contender, range(20)))
    good = sum(x[0] == 201 for x in rr)
    full = sum(x[0] == 409 and x[1]["code"] == "SLOT_FULL" for x in rr)
    assert (good, full, slot("s3")["remaining"]) == (1, 19, 0), (good, full, rr)
    print(
        "PASS last slot: 20 independent accounts, 1 success, 19 SLOT_FULL, 0 remaining"
    )


if __name__ == "__main__":
    run()
