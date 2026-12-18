"""Read-only synthetic Qwen evaluation. Uses the real configured HTTP feature, never a fallback stub.
For score sweeps use an isolated profiling app with threshold=0 and an explicitly recorded timeout.
Run tune BEFORE holdout; holdout only scores a frozen threshold and reports it without further tuning.
"""

import argparse, datetime, json, os, time, urllib.request
from pathlib import Path
from collections import Counter


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--base", required=True)
    p.add_argument("--split", choices=["tune", "holdout"], required=True)
    p.add_argument("--threshold", type=float, required=True)
    p.add_argument("--acquisition-threshold", type=float, default=0.0)
    p.add_argument("--deadline-ms", type=int, required=True)
    p.add_argument("--model-digest", required=True)
    p.add_argument("--out", type=Path, required=True)
    a = p.parse_args()
    cases = json.loads(Path(__file__).with_name("synthetic-cases.json").read_text())
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    evidence = []
    for c in cases:
        if c["split"] != a.split:
            continue
        req = urllib.request.Request(
            a.base.rstrip("/") + "/api/v1/triage/semantic",
            data=json.dumps({"text": c["text"]}, ensure_ascii=False).encode(),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        start = time.monotonic()
        with opener.open(req, timeout=a.deadline_ms / 1000 + 10) as response:
            v = json.load(response)["data"]
        ms = round((time.monotonic() - start) * 1000)
        evidence.append(
            dict(
                id=c["id"],
                family=c["family"],
                acceptable=c["acceptableTags"],
                expectedDept=c["department"],
                tags=sorted({t for i in v["items"] for t in i["matched"]}),
                depts=sorted({i["departmentId"] for i in v["items"]}),
                score=v.get("score"),
                status=v["status"],
                reason=v.get("reasonCode"),
                version=v["version"],
                elapsedMs=ms,
            )
        )
        print(c["id"], v["status"], v.get("score", v.get("reasonCode")), ms, flush=True)

    def metrics(t):
        accepted = [r for r in evidence if r["status"] == "MATCH" and r["score"] >= t]
        wrong = [
            r["id"]
            for r in accepted
            if len(r["tags"]) != 1
            or r["tags"][0] not in r["acceptable"]
            or r["depts"] != [r["expectedDept"]]
        ]
        unwanted = [r["id"] for r in accepted if not r["acceptable"]]
        return dict(
            threshold=t,
            total=len(evidence),
            recommended=len(accepted),
            wrong=wrong,
            shouldAbstainButRecommended=unwanted,
            wrongDepartment=[
                r["id"]
                for r in accepted
                if r["acceptable"] and r["depts"] != [r["expectedDept"]]
            ],
            wrongLabelWithRightDepartment=[
                r["id"]
                for r in accepted
                if r["acceptable"]
                and r["depts"] == [r["expectedDept"]]
                and r["id"] in wrong
            ],
            correct=len(accepted) - len(wrong),
            coverage=round(len(accepted) / len(evidence), 4),
            riskAmongRecommended=(
                round(len(wrong) / len(accepted), 4) if accepted else None
            ),
        )

    thresholds = [0.70, 0.80, 0.90] if a.split == "tune" else [a.threshold]
    result = dict(
        type="Real Ollama via Spring HTTP; synthetic evaluation, not clinical validation",
        model="qwen3:4b-instruct",
        modelManifestSha256=a.model_digest,
        promptVersion="labels-v2",
        split=a.split,
        measuredAtUTC=datetime.datetime.now(datetime.timezone.utc).isoformat(),
        acquisitionTimeoutMs=a.deadline_ms,
        acquisitionThreshold=a.acquisition_threshold,
        metrics=[metrics(t) for t in thresholds],
        outcomes=dict(Counter(r["reason"] or "MATCH" for r in evidence)),
        records=evidence,
    )
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(result["metrics"], ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
