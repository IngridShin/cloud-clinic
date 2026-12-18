"""Real browser + Spring + dedicated MySQL. CLINIC_AI_VERIFY=real uses only a real Ollama.
'faults' serves explicitly controlled responses on a TEST-ONLY port to exercise A18.
Run as CLINIC_EXTRA_TEST=... inside tests/local-mysql.sh. Never run on an ordinary database.
"""

import json, os, shutil, subprocess, sys, threading, time, urllib.request
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root / "tests"))
from dbfixture import sql
from smoke import call, login

A17 = "上次来过，这回想再约一次"
mode = os.environ["CLINIC_AI_VERIFY"]
assert mode in {"faults", "real"}
scenario = "LOW_SCORE"


def book_state():
    return sql(
        "SELECT id,capacity FROM slot ORDER BY id; SELECT id,slot_id,status FROM appointment ORDER BY id; SELECT id,target_slot_id,status FROM slot_hold ORDER BY id"
    )


class Fault(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        assert self.path == "/api/tags"
        digest = (
            "0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0"
            if scenario != "MODEL_CHANGED"
            else "0" * 64
        )
        entry = {"name": "qwen3:4b-instruct"}
        if scenario != "DIGEST_MISSING":
            entry["digest"] = digest
        raw = json.dumps(
            {"models": [] if scenario == "MODEL_MISSING" else [entry]}
        ).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self):
        assert self.path == "/api/chat" and "Authorization" not in self.headers
        d = json.loads(self.rfile.read(int(self.headers["content-length"])))
        assert (
            d["model"] == "qwen3:4b-instruct"
            and d["stream"] is False
            and "score" in d["format"]["properties"]
        )
        assert len(d["messages"]) == 2 and set(
            json.loads(d["messages"][1]["content"])
        ) == {"虚构描述"}
        # Draft-only labels must not even enter the model's allowlist.
        assert "未发布示例" not in d["format"]["properties"]["tag"]["enum"]
        current = scenario
        if current == "UNAVAILABLE":
            self.send_error(503)
            return
        if current == "TIMEOUT":
            time.sleep(float(os.getenv("CLINIC_AI_TIMEOUT_MS", "3000")) / 1000 + 0.4)
        if current == "RETIRED_DURING_CALL":
            sql("UPDATE department SET status='INACTIVE' WHERE id='joint'")
        pred = {
            "LOW_SCORE": ("复诊", 60),
            "NO_MATCH": ("", 0),
            "INVALID_TAG": ("未发布示例", 99),
            "RETIRED_DURING_CALL": ("运动", 99),
        }.get(current, ("复诊", 95))
        out = json.dumps(
            {
                "model": d["model"],
                "done": True,
                "done_reason": "stop",
                "message": {"content": json.dumps({"tag": pred[0], "score": pred[1]})},
            }
        ).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        try:
            self.wfile.write(out)
        except (BrokenPipeError, ConnectionResetError):
            pass


assert os.getenv("CLINIC_DISPOSABLE") == "1"
stub = None
if mode == "faults":
    url = urlparse(os.environ["CLINIC_OLLAMA_URL"])
    assert url.hostname == "127.0.0.1" and url.port != 11434
    stub = ThreadingHTTPServer((url.hostname, url.port), Fault)
    threading.Thread(target=stub.serve_forever, daemon=True).start()
base = os.environ["CLINIC_BASE"]
port = os.environ.get("CLINIC_TEST_UI_PORT", "15217")
site = "http://127.0.0.1:" + port
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
vite = subprocess.Popen(
    [
        os.environ.get("NODE") or shutil.which("node"),
        "node_modules/vite/bin/vite.js",
        "--host",
        "127.0.0.1",
        "--port",
        port,
        "--strictPort",
    ],
    cwd=root / "frontend",
    env={**os.environ, "CLINIC_API": base},
    stdout=subprocess.DEVNULL,
    stderr=subprocess.STDOUT,
)
try:
    for _ in range(80):
        try:
            opener.open(site, timeout=1).close()
            break
        except OSError:
            time.sleep(0.15)
    else:
        raise RuntimeError("Vite not ready")
    if mode == "faults":
        draft = call(
            "/admin/rules",
            "POST",
            {
                "departmentId": "general",
                "reason": "测试草稿；不发布",
                "tags": ["未发布示例"],
            },
            token=login("staff"),
            expected=201,
        )
        assert draft["status"] == "DRAFT"
        assert (
            sql(
                "select count(*) from triage_rule_tag t join triage_rule r on t.rule_id=r.id and t.version=r.version where t.tag='未发布示例' and r.status='DRAFT'"
            )
            == "1"
        )
    before = book_state()
    if mode == "real" and os.getenv("CLINIC_AI_MEASURE_COLD") == "1":
        # Deliberate model load/unload is opt-in and restricted to a dedicated local test Ollama.
        oh = os.environ["CLINIC_OLLAMA_URL"]
        host = urlparse(oh)
        assert host.hostname == "127.0.0.1" and host.port != 11434

        def model_request(path, data):
            q = urllib.request.Request(
                oh + path,
                data=json.dumps(data).encode(),
                headers={"Content-Type": "application/json"},
            )
            with opener.open(q, timeout=90) as r:
                return json.load(r)

        model = "qwen3:4b-instruct"
        model_request(
            "/api/generate", {"model": model, "keep_alive": 0, "stream": False}
        )
        for _ in range(120):
            with opener.open(oh + "/api/ps") as rr:
                loaded = any(x["name"] == model for x in json.load(rr)["models"])
            if not loaded:
                break
            time.sleep(0.25)
        assert not loaded
        st = time.monotonic()
        cool = call("/triage/semantic", "POST", {"text": A17})
        ms = round((time.monotonic() - st) * 1000)
        print(
            "REAL cold default-budget response:",
            cool["status"],
            cool.get("reasonCode"),
            ms,
            "ms",
            flush=True,
        )
        assert book_state() == before
        started = time.monotonic()
        subprocess.run(
            [
                os.getenv("JAVA", "java"),
                "-Dloader.main=clinic.triage.Prewarm",
                "-cp",
                str(root / "backend/target/cloud-clinic-1.0.0.jar"),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
            ],
            check=True,
            timeout=80,
        )
        print(
            "Read-only neutral application-prompt warm-up, ms:",
            round((time.monotonic() - started) * 1000),
            flush=True,
        )
        assert book_state() == before
    for bad in [
        {"text": "  "},
        {"text": "a" * 501},
        {"text": "演示", "patientId": "p01"},
        {"text": []},
    ]:
        call("/triage/semantic", "POST", bad, expected=400)
    with sync_playwright() as play:
        browser = play.chromium.launch(
            executable_path=os.environ.get("QA_CHROMIUM") or shutil.which("chromium"),
            args=["--no-sandbox", "--disable-dev-shm-usage"],
        )
        page = browser.new_page(viewport={"width": 390, "height": 844}, locale="zh-CN")
        events = []
        errs = []
        page.on("pageerror", lambda e: errs.append(str(e)))
        page.on(
            "request", lambda req: events.append((req.method, urlparse(req.url).path))
        )
        page.goto(site)
        box = page.get_by_test_id("ai-triage")
        select = page.get_by_label("科室", exact=True)
        expect(page.locator(".card").first).to_be_visible()
        expect(select.locator("option[value=joint]")).to_have_count(1)
        with page.expect_response(lambda r: "/api/v1/slots?" in r.url):
            select.select_option("joint")
        expect(page.locator(".meta").filter(has_text="关节门诊").first).to_be_visible()
        box.locator("summary").click()
        if mode == "real":
            assert not call("/triage", "POST", {"text": A17})["items"]
        for case in (
            ["A17"]
            if mode == "real"
            else [
                "TIMEOUT",
                "UNAVAILABLE",
                "LOW_SCORE",
                "NO_MATCH",
                "INVALID_TAG",
                "RETIRED_DURING_CALL",
                "MODEL_CHANGED",
                "DIGEST_MISSING",
                "MODEL_MISSING",
            ]
        ):
            scenario = case
            text = A17 if mode == "real" else ("虚构验收标识 " + case)
            box.get_by_label("虚构的就诊描述").fill(text)
            events.clear()
            started = time.monotonic()
            with page.expect_response(
                lambda r: r.url.endswith("/triage/semantic"), timeout=15000
            ) as received:
                box.get_by_role("button", name="匹配演示标签").click()
            data = received.value.json()["data"]
            elapsed = round((time.monotonic() - started) * 1000)
            assert book_state() == before
            assert not any(
                p.endswith("/slots")
                or p.endswith("/appointments")
                or p.endswith("/holds")
                for _, p in events
            ), events
            if mode == "real":
                assert (
                    data["status"] == "MATCH"
                    and data["items"][0]["departmentId"] == "general"
                    and "复诊" in data["items"][0]["matched"]
                ), data
                expect(box.get_by_text("规则理由", exact=False).first).to_contain_text(
                    "日常咨询与复诊"
                )
                assert select.input_value() == "joint"
                if os.environ.get("CLINIC_AI_CAPTURES"):
                    cap = Path(os.environ["CLINIC_AI_CAPTURES"])
                    cap.mkdir(parents=True, exist_ok=True)
                    box.screenshot(path=str(cap / "A17-real.png"))
                with page.expect_response(
                    lambda r: "/api/v1/slots?" in r.url
                    and "departmentId=general" in r.url
                ):
                    box.get_by_role("button", name="确认科室并查号").click()
                print(
                    "PASS A17 REAL Qwen ->",
                    data["items"][0]["name"],
                    data["items"][0]["matched"],
                    data["version"],
                    "score",
                    data["score"],
                    "observed UI response ms",
                    elapsed,
                    flush=True,
                )
            else:
                if case == "RETIRED_DURING_CALL":
                    sql("UPDATE department SET status='ACTIVE' WHERE id='joint'")
                assert (
                    data["status"] == "FALLBACK"
                    and data["items"] == []
                    and data["reasonCode"]
                    == (
                        {
                            "RETIRED_DURING_CALL": "INVALID_TAG",
                            "DIGEST_MISSING": "MODEL_CHANGED",
                            "MODEL_MISSING": "UNAVAILABLE",
                        }.get(case, case)
                    )
                ), data
                expect(box.get_by_text("未推荐科室", exact=False)).to_be_visible()
                assert not box.get_by_role("button", name="确认科室并查号").count()
                box.get_by_role("button", name="手动选择科室").click()
                expect(select).to_be_focused()
                target = "general" if select.input_value() == "joint" else "joint"
                with page.expect_response(
                    lambda r: "/api/v1/slots?" in r.url
                    and "departmentId=" + target in r.url
                ):
                    select.select_option(target)
                print(
                    "PASS A18 CONTROLLED",
                    case,
                    "manual lookup, unchanged capacity/appointments/holds",
                    flush=True,
                )
            assert book_state() == before and not any(
                m not in ("GET", "HEAD") and p != "/api/v1/triage/semantic"
                for m, p in events
            )
        assert not errs, errs
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        assert "虚构验收标识" not in page.evaluate(
            "JSON.stringify(sessionStorage)+JSON.stringify(localStorage)"
        )
        browser.close()
finally:
    if stub:
        stub.shutdown()
        stub.server_close()
    vite.terminate()
    vite.wait(timeout=10)
