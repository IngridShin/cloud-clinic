#!/usr/bin/env bash
# Creates a disposable DB and launches MySQL, Spring, and tests IN THE SAME environment.
# For installed MySQL server, client, Java, Python3; no root/sudo; no existing DB touched.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${MYSQLD:=mysqld}" "${MYSQL:=mysql}" "${JAVA:=java}"
: "${CLINIC_TEST_DB_PORT:=33317}" "${CLINIC_PORT:=18080}"
export CLINIC_DISPOSABLE=1 CLINIC_TEST_DB_PORT CLINIC_PORT CLINIC_BASE="http://127.0.0.1:$CLINIC_PORT"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/cloud-clinic-test.XXXXXXXX")"; chmod 700 "$WORK"; : > "$WORK/.clinic-test-owned"
dbpid=''; apppid=''
cleanup(){ [[ -z "$apppid" ]] || kill "$apppid" 2>/dev/null || :; [[ -z "$dbpid" ]] || kill "$dbpid" 2>/dev/null || :; wait 2>/dev/null || :;
    if [[ "${CLINIC_KEEP_TEST_ARTIFACTS:-0}" = 1 ]]; then echo "Kept test files: $WORK";
    else python3 - "$WORK" <<'CLEAN'
from pathlib import Path
import sys, shutil
p=Path(sys.argv[1])
if p.name.startswith('cloud-clinic-test.') and not p.is_symlink() and (p/'.clinic-test-owned').is_file():
    shutil.rmtree(p)
CLEAN
    fi
}
trap cleanup EXIT
extra=(); [[ -z "${MYSQL_BASEDIR:-}" ]] || extra+=("--basedir=$MYSQL_BASEDIR")
"$MYSQLD" --no-defaults "${extra[@]}" --initialize-insecure --datadir="$WORK/data" --log-error="$WORK/mysql-init.log"
"$MYSQLD" --no-defaults "${extra[@]}" --datadir="$WORK/data" --port="$CLINIC_TEST_DB_PORT" --bind-address=127.0.0.1 --socket= --mysqlx=OFF --skip-log-bin --secure-file-priv=NULL --pid-file="$WORK/mysql.pid" --log-error="$WORK/mysql.log" & dbpid=$!
opts=(--no-defaults --protocol=TCP -h127.0.0.1 -P"$CLINIC_TEST_DB_PORT" --connect-timeout=2)
ready=0
for _ in {1..75}; do kill -0 "$dbpid" || { tail -10 "$WORK/mysql.log"; exit 1; }; if "$MYSQL" "${opts[@]}" -uroot -Nse 'SELECT 1' >/dev/null 2>&1; then ready=1; break;fi;sleep .2;done
[[ "$ready" = 1 ]] || { echo 'MySQL unavailable';tail -12 "$WORK/mysql.log";exit 1; }
# Require ownership of the connected instance before initialization.
actual="$("$MYSQL" "${opts[@]}" -uroot -Nse 'SELECT @@datadir')"; [[ "${actual%/}" = "$WORK/data" ]] || { echo 'Not the disposable database';exit 1; }
CLINIC_DB_PASSWORD="$(python3 -c 'import secrets;print(secrets.token_hex(24))')"; CLINIC_DEMO_PASSWORD="$(python3 -c 'import secrets;print(secrets.token_hex(16))')"; rootpw="$(python3 -c 'import secrets;print(secrets.token_hex(24))')"
export CLINIC_DB_PASSWORD CLINIC_DEMO_PASSWORD CLINIC_DB_USER=clinic
export CLINIC_DB_URL="jdbc:mysql://127.0.0.1:$CLINIC_TEST_DB_PORT/cloud_clinic?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true"
"$MYSQL" "${opts[@]}" -uroot <<< "CREATE DATABASE cloud_clinic CHARACTER SET utf8mb4; CREATE USER 'clinic'@'127.0.0.1' IDENTIFIED BY '$CLINIC_DB_PASSWORD'; GRANT ALL ON cloud_clinic.* TO 'clinic'@'127.0.0.1'; ALTER USER 'root'@'localhost' IDENTIFIED BY '$rootpw';"
sql(){ MYSQL_PWD="$CLINIC_DB_PASSWORD" "$MYSQL" "${opts[@]}" -uclinic cloud_clinic "$@"; }
sql < "$ROOT/database/schema.sql"; sql < "$ROOT/database/seed.sql"
echo "Using MySQL $(sql -Nse 'SELECT VERSION()') on dedicated random-password test DB."
"$JAVA" -jar "$ROOT/backend/target/cloud-clinic-1.0.0.jar" > "$WORK/app.log" 2>&1 & apppid=$!
ready=0
for _ in {1..160}; do kill -0 "$apppid" || { tail -30 "$WORK/app.log";exit 1; }; if curl --noproxy '*' -sf "$CLINIC_BASE/api/v1/ready" >/dev/null; then ready=1;break;fi;sleep .25;done
[[ "$ready" = 1 ]] || { echo "Application or seeded clinical roles are not ready";tail -30 "$WORK/app.log";exit 1; }
python3 "$ROOT/tests/smoke.py" || { tail -45 "$WORK/app.log";exit 1; }
test "$(sql -Nse "SELECT COUNT(*) FROM appointment WHERE slot_id='s3' AND status='ACTIVE'")" = 1
test "$(sql -Nse "SELECT COUNT(*) FROM outbox_event WHERE event_type='CANCEL_RELEASE' AND slot_id='s1'")" = 1
echo 'PASS SQL: exactly one active booking for the contended slot; one release event for ten cancellation retries.'
if [[ -n "${CLINIC_EXTRA_TEST:-}" ]]; then
    python3 "$CLINIC_EXTRA_TEST"
    if grep -Fq '虚构验收标识' "$WORK/app.log"; then echo "Unexpected semantic input in backend log"; exit 1; fi
fi
if [[ "${CLINIC_FULL_TEST:-0}" = 1 ]]; then
    python3 "$ROOT/tests/normalization.py"
    python3 "$ROOT/tests/acceptance.py"
    python3 "$ROOT/tests/expiry-race.py"
    python3 "$ROOT/tests/failure-recovery.py"
    python3 "$ROOT/tests/connections.py"
    PYTHONPATH="$ROOT/tests" python3 -c "from smoke import call; call('/triage','POST',{'text':'QA_PRIVATE_TEXT_88a32a'})"
    if grep -Fq QA_PRIVATE_TEXT_88a32a "$WORK/app.log"; then echo 'Unexpected raw triage text in app log'; exit 1; fi
    echo 'PASS NF04: unique mock free-text marker absent from backend application log.'
    sql < "$ROOT/tests/load-fixture.sql"
    [[ "$(sql -Nse "SELECT COUNT(*) FROM doctor WHERE department_id='load-dep'")" = 100 ]]
    [[ "$(sql -Nse "SELECT COUNT(*) FROM slot WHERE id LIKE 'load-sc-%'")" = 10000 ]]
    python3 "$ROOT/tests/performance.py"
fi
if [[ "${CLINIC_BROWSER_TEST:-0}" = 1 ]]; then python3 "$ROOT/tests/browser.py"; fi
echo 'Local validation complete. Test database is disposable.'
