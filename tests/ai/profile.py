"""Fresh disposable DB; start with real pinned local Ollama running, threshold=0. Profile mode only."""

import os, pathlib, time, sys, subprocess, json, urllib.request

root = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root / "tests"))
from dbfixture import sql

assert os.environ.get("CLINIC_DISPOSABLE") == "1"
level = float(os.environ["CLINIC_AI_THRESHOLD"])
assert level == 0 or (
    os.environ["CLINIC_PROFILE_SPLIT"] == "holdout"
    and level == float(os.environ["CLINIC_EVAL_THRESHOLD"])
)
split = os.environ["CLINIC_PROFILE_SPLIT"]
assert split in {"tune", "holdout"}
out = pathlib.Path(os.environ["CLINIC_AI_EVIDENCE"])
out.mkdir(parents=True, exist_ok=True)
op = urllib.request.build_opener(urllib.request.ProxyHandler({}))
base = os.environ["CLINIC_BASE"]
oh = os.environ["CLINIC_OLLAMA_URL"]
model = "qwen3:4b-instruct"
digest = "0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0"
with op.open(oh + "/api/tags") as r:
    assert any(
        x["name"] == model and x["digest"] == digest for x in json.load(r)["models"]
    )
catalog = sql("select group_concat(distinct tag order by tag) from triage_rule_tag")
assert set(catalog.split(",")) == {"复诊", "健康咨询", "关节", "运动", "活动", "全科"}


def post(url, data):
    req = urllib.request.Request(
        url,
        data=json.dumps(data).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with op.open(req, timeout=75) as r:
        return json.load(r)


if split == "tune":
    # Verify actual unloaded model (not merely an idle process) before recording cold and warm calls.
    post(oh + "/api/generate", {"model": model, "keep_alive": 0, "stream": False})
    for _ in range(120):
        with op.open(oh + "/api/ps") as r:
            loaded = any(x["name"] == model for x in json.load(r)["models"])
        if not loaded:
            break
        time.sleep(0.25)
    assert not loaded
    records = []
    for label in ["cold", "warm-1", "warm-2", "warm-3"]:
        start = time.monotonic()
        v = post(
            base + "/api/v1/triage/semantic", {"text": "上次来过，这回想再约一次"}
        )["data"]
        records.append(
            dict(
                run=label,
                elapsedMs=round((time.monotonic() - start) * 1000),
                status=v["status"],
                score=v.get("score"),
                tags=[t for i in v["items"] for t in i["matched"]],
                version=v["version"],
                reason=v.get("reasonCode"),
            )
        )
    (out / "latency-profile.json").write_text(
        json.dumps(
            {
                "profileTimeoutMs": int(os.environ["CLINIC_AI_TIMEOUT_MS"]),
                "fixture": "A17",
                "records": records,
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n"
    )
    print(records, flush=True)
subprocess.run(
    [
        sys.executable,
        str(root / "tests/ai/evaluate.py"),
        "--base",
        base,
        "--split",
        split,
        "--threshold",
        os.environ["CLINIC_EVAL_THRESHOLD"],
        "--acquisition-threshold",
        str(level),
        "--deadline-ms",
        os.environ["CLINIC_AI_TIMEOUT_MS"],
        "--model-digest",
        digest,
        "--out",
        str(out / (split + ".json")),
    ],
    check=True,
)
