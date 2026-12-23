#!/usr/bin/env python3
"""检索延迟测量：对评测集每题调 /api/kb/search，多次采样，输出 P50/P95。"""
import argparse
import csv
import json
import os
import statistics
import sys
import time
import urllib.parse
import urllib.request

import eval_scope

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def search(base, token, group_id, question, topk=5):
    qs = urllib.parse.urlencode({"q": question, "groupId": group_id, "selfQq": eval_scope.account(), "topK": topk})
    req = urllib.request.Request(f"{base}/api/kb/search?{qs}")
    req.add_header("Cookie", f"qqai_token={token}")
    start = time.perf_counter()
    with urllib.request.urlopen(req, timeout=30) as resp:
        resp.read()
    return (time.perf_counter() - start) * 1000.0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8081")
    ap.add_argument("--token", default=os.environ.get("QQAI_TOKEN", ""))
    ap.add_argument("--file", default=os.path.join(REPO, "bench/rag/questions.jsonl"))
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--topk", type=int, default=5)
    ap.add_argument("--out", default=os.path.join(REPO, "bench/rag/results/latency.csv"))
    args = ap.parse_args()
    if not os.environ.get("QQAI_SELF_QQ", "").strip():
        ap.error("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    if not args.token:
        print("missing --token or QQAI_TOKEN", file=sys.stderr)
        return 2
    with open(args.file, encoding="utf-8") as f:
        items = [json.loads(line) for line in f if line.strip()]

    # 预热（首次请求含类加载/连接池初始化）
    for _ in range(3):
        search(args.base, args.token, items[0]["group_id"], items[0]["question"], args.topk)

    latencies = []
    rows = []
    for it in items:
        runs = []
        for _ in range(args.runs):
            ms = search(args.base, args.token, it["group_id"], it["question"], args.topk)
            runs.append(ms)
            latencies.append(ms)
        rows.append({"id": it.get("id"), "type": it.get("type"),
                     "mean_ms": round(statistics.mean(runs), 2),
                     "min_ms": round(min(runs), 2), "max_ms": round(max(runs), 2)})

    latencies.sort()

    def pct(p):
        if not latencies:
            return 0.0
        idx = min(len(latencies) - 1, int(round((p / 100.0) * (len(latencies) - 1))))
        return latencies[idx]

    summary = {
        "questions": len(items), "runs_per_question": args.runs, "samples": len(latencies),
        "p50_ms": round(pct(50), 2), "p95_ms": round(pct(95), 2),
        "mean_ms": round(statistics.mean(latencies), 2), "max_ms": round(max(latencies), 2),
    }
    print(json.dumps(summary, ensure_ascii=False))
    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["id", "type", "mean_ms", "min_ms", "max_ms"])
        w.writeheader()
        w.writerows(rows)
    with open(os.path.join(os.path.dirname(args.out) or ".", "latency-summary.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
