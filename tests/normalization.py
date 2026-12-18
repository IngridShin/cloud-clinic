"""N01-N05: schema and contract regression on the runner-owned disposable database."""

import datetime
import subprocess

from dbfixture import args, env, sql
from smoke import call, key, login


def reject(statement, sqlstate):
    # Negative schema checks are isolated in this disposable database; only fixed test SQL/IDs.
    p = subprocess.run(
        args() + ["-e", statement], env=env(), capture_output=True, text=True
    )
    assert p.returncode and sqlstate in p.stderr, (p.returncode, p.stderr)


def check(label):
    print("PASS", label, flush=True)


def selected(rows, field, target):
    return next(row for row in rows["items"] if row[field] == target)


assert (
    sql(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'"
    )
    == "36"
)
assert (
    sql(
        "SELECT COUNT(*) FROM information_schema.views WHERE table_schema=DATABASE() AND table_name='resolved_grant'"
    )
    == "1"
)
assert (
    sql(
        """SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND
 ((table_name IN ('grant_request','access_grant') AND column_name='scopes')
  OR (table_name='triage_rule' AND column_name='tags') OR (table_name='inbox_message' AND column_name IN ('kind','ref_id')))"""
    )
    == "0"
)
reject("INSERT INTO triage_rule_tag VALUES ('rule-g',1,'全科',9)", "1062")
reject("INSERT INTO triage_rule_tag VALUES ('rule-g',1,'另一个',1)", "1062")
reject("INSERT INTO triage_rule_tag VALUES ('rule-g',999,'虚构',1)", "1452")
reject("INSERT INTO grant_request_scope VALUES ('no-such-request','READ')", "1452")
reject("INSERT INTO access_grant_scope VALUES ('no-such-grant','READ')", "1452")
assert (
    sql(
        "SELECT EXTRA FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='subscription' AND column_name='expires_at'"
    )
    == "VIRTUAL GENERATED"
)
check(
    "N01: 23 baseline + 5 outpatient + 8 completion tables + resolved_grant view; legacy collection/derived inbox columns absent, key uniqueness and referential integrity enforced."
)

proxy, owner, staff = login("demo17"), login("demo18"), login("staff")
expiry = (
    (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=2))
    .replace(microsecond=0)
    .isoformat()
)
rq = call(
    "/grant-requests",
    "POST",
    {"patientId": "p18", "scope": ["READ", "BOOK", "BOOK"], "expiresAt": expiry},
    proxy,
    expected=201,
)["applicationId"]
assert selected(call("/grant-requests", token=owner), "applicationId", rq)["scope"] == [
    "BOOK",
    "READ",
]
reject(f"INSERT INTO grant_request_scope VALUES ('{rq}','READ')", "1062")
reject(f"INSERT INTO grant_request_scope VALUES ('{rq}','UNKNOWN')", "3819")
assert sql(f"SELECT COUNT(*) FROM grant_request_scope WHERE request_id='{rq}'") == "2"
form = {"applicationId": rq, "scope": ["READ"], "expiresAt": expiry}
call("/grants", "POST", dict(form, scope=["CANCEL"]), owner, expected=400)
assert sql(f"SELECT COUNT(*) FROM access_grant WHERE request_id='{rq}'") == "0"
gid = call("/grants", "POST", form, owner)["grantId"]
assert (
    call("/grants", "POST", dict(form, scope=["READ", "BOOK"]), owner)["grantId"] == gid
)
assert selected(call("/grants", token=proxy), "grantId", gid)["scope"] == ["READ"]
assert sql(f"SELECT COUNT(*) FROM access_grant_scope WHERE grant_id='{gid}'") == "1"
assert (
    sql(
        f"SELECT COUNT(*) FROM access_grant WHERE id='{gid}' AND direct_proxy_id IS NULL AND direct_patient_id IS NULL AND request_id='{rq}'"
    )
    == "1"
)
reject(f"UPDATE access_grant SET direct_patient_id='p18' WHERE id='{gid}'", "3819")
call("/appointments", "POST", {"slotId": "s1", "patientId": "p18"}, proxy, key(), 403)
assert call("/grants/" + gid, "DELETE", token=owner)["status"] == "REVOKED"
assert call("/grants", "POST", form, owner)["status"] == "REVOKED"
check(
    "N02: requested scopes remain independent from approved subset; retry cannot expand/revive approval, read-only grant cannot book."
)

direct = call(
    "/grants",
    "POST",
    {"proxyId": "u17", "scope": ["BOOK", "READ"], "expiresAt": expiry},
    owner,
)["grantId"]
assert (
    sql(
        f"SELECT COUNT(*) FROM access_grant WHERE id='{direct}' AND request_id IS NULL AND direct_proxy_id='u17' AND direct_patient_id='p18'"
    )
    == "1"
)
assert (
    sql(
        f"SELECT COUNT(*) FROM resolved_grant WHERE id IN ('{gid}','{direct}') AND proxy_id='u17' AND patient_id='p18'"
    )
    == "2"
)
assert selected(call("/grants", token=proxy), "grantId", direct)["scope"] == [
    "BOOK",
    "READ",
]
reject(f"UPDATE access_grant SET direct_proxy_id=NULL WHERE id='{direct}'", "3819")
assert call("/grants/" + direct, "DELETE", token=owner)["status"] == "REVOKED"
from smoke import today

sub = call(
    "/subscriptions",
    "POST",
    {
        "patientId": "p18",
        "departmentId": "general",
        "from": today(6),
        "to": today(7),
        "period": "AM",
    },
    owner,
    expected=201,
)
instant = datetime.datetime.fromisoformat(sub["expiresAt"].replace("Z", "+00:00"))
assert instant == datetime.datetime.fromisoformat(today(7) + "T16:00:00+00:00")
assert (
    sql(
        f"SELECT expires_at = TIMESTAMP(day_to,'16:00:00') FROM subscription WHERE id='{sub['subscriptionId']}'"
    )
    == "1"
)
call("/subscriptions/" + sub["subscriptionId"], "DELETE", token=owner)
check(
    "N03: direct and request-backed grants resolve identical subjects, while exclusive origin is also enforced by MySQL."
)

draft = {
    "departmentId": "general",
    "tags": ["NTagX", "NTagY", "NTagX"],
    "reason": "normalized rule",
}
rid = call("/admin/rules", "POST", draft, staff, expected=201)["ruleId"]
assert not call("/triage", "POST", {"tags": ["NTagX"]})["items"]
call("/admin/rules/" + rid + "/publish", "POST", {"version": 1}, staff)
hit = call("/triage", "POST", {"tags": ["NTagX", "NTagY"]})
assert (
    hit["items"][0]["matched"] == ["NTagX", "NTagY"]
    and hit["items"][0]["reasons"] == ["normalized rule"]
    and hit["version"] == rid + ":1"
)
assert (
    selected(call("/admin/rules", token=staff), "ruleId", rid)["tags"] == "NTagX,NTagY"
)
assert (
    selected(call("/admin/rules", token=staff), "ruleId", "rule-g")["tags"]
    == "健康咨询,复诊,全科"
)
call(
    "/admin/rules", "POST", dict(draft, ruleId=rid, tags=["NTagZ"]), staff, expected=201
)
assert not call("/triage", "POST", {"tags": ["NTagZ"]})["items"]
call("/admin/rules/" + rid + "/publish", "POST", {"version": 2}, staff)
assert (
    not call("/triage", "POST", {"tags": ["NTagX"]})["items"]
    and call("/triage", "POST", {"tags": ["NTagZ"]})["version"] == rid + ":2"
)
assert (
    sql(f"SELECT COUNT(*) FROM triage_rule_tag WHERE rule_id='{rid}' AND version=1")
    == "2"
)
check(
    "N04: published tags isolated by rule/version, duplicate input collapsed, reasons/versions not repeated, legacy admin tag display preserved."
)

# Atomically insert a deliberately invalid pair into a new parent; rollback must remove both rows.
# No triggers or app-level test switches. Transaction terminates on the failing SQL client session.
reject(
    "START TRANSACTION; INSERT INTO grant_request(id,proxy_id,patient_id,expires_at) VALUES ('qa-norm-atomic','u17','p18',UTC_TIMESTAMP()+INTERVAL 1 DAY); INSERT INTO grant_request_scope VALUES ('qa-norm-atomic','READ'); INSERT INTO grant_request_scope VALUES ('qa-norm-atomic','UNLISTED')",
    "3819",
)
assert sql("SELECT COUNT(*) FROM grant_request WHERE id='qa-norm-atomic'") == "0"
assert (
    sql("SELECT COUNT(*) FROM grant_request_scope WHERE request_id='qa-norm-atomic'")
    == "0"
)
check(
    "N05: invalid member rolls back its parent and prior detail row in one MySQL transaction."
)
