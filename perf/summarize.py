"""Recompute statistics for one run directory, with no database connection."""
import csv
import json
import statistics as st
import sys
from pathlib import Path

folder = Path(sys.argv[1])
samples = list(csv.DictReader((folder / "mysql.csv").open(encoding="utf-8-sig")))
report = {}


def resource(run):
    points = [s for s in samples if run["startMs"] <= int(s["ts"]) <= run["endMs"]]
    return dict(samples=len(points),
                peakRssMiB=max((int(r["rss"]) for r in points), default=0)/1048576 if points else None,
                cpuMs=(int(points[-1]["cpu100ns"])-int(points[0]["cpu100ns"]))/10000 if len(points)>1 else None)


def spread(values):
    return {"median":st.median(values),"min":min(values),"max":max(values),"range":max(values)-min(values)}


def load(name):
    path = folder / name
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8-sig"))


def signals(r):
    if "trafficBefore" not in r:
        return {}
    return {k:r["trafficAfter"][k]-v for k,v in r["trafficBefore"].items()}


def segment(data, label):
    result = []
    for row in data:
        measured = row[label] if label else row
        result.append({**resource(measured), "wallMs":measured["wallMs"],
                       "meanMs":measured.get("meanMs",measured["wallMs"]),
                       "trafficDelta":signals(row)})
    return {"rounds":result, "stats":spread([r["meanMs"] for r in result])}


if obs := load("cycles.json"):
    rounds = [r for r in obs if r["label"]!="warmup"]
    all_cycles = [c for r in rounds for c in r["cycles"]]
    total = sum(c["pairMs"] for c in all_cycles)
    report["observe"] = segment(rounds,None)
    report["observe"].update(
        share={k:sum(c[k]["elapsed"] for c in all_cycles)/1e9/total for k in ("last","unread")},
        busyFraction=total/sum(c["intervalMs"] for c in all_cycles),
        intervalsMs=spread([st.mean(c["intervalMs"] for c in r["cycles"]) for r in rounds]),
        meanMs={k:st.mean(c[k]["elapsed"] for c in all_cycles)/1e9 for k in ("last","unread")},
        consistent=all(r["consistent"] for r in rounds) and len({r["before"]["fingerprint"] for r in rounds})==1)
if diag := load("diagnosis.json"):
    report["profile"] = {k:segment(diag["runs"][1:],k) for k in ("last","unread")}
    report["scale"] = [{k:segment(group["runs"][1:],k) for k in ("last","unread")} for group in diag["scale"]]
if data := load("neighbors.json"):
    for k in [3,5]:
        results = [r for r in data["runs"] if r["round"]>0 and r["k"]==k]
        report[f"k{k}"] = segment(results,None)
        report[f"k{k}"]["p95ByRoundMs"] = [r["p95Ms"] for r in results]
if probe := load("probe.json"):
    report["probe"] = {"summary":probe["summary"], "pairResources":[
        {**resource(r), "trafficDelta":signals(r)} for r in probe["runs"][1:]]}
print(json.dumps(report, indent=2, ensure_ascii=True))
