#!/usr/bin/env python3
"""RAG 关键词/混合检索评测：读取 questions.jsonl，调 /api/kb/search，算 Recall@K 与 MRR。

用法：
  python bench/rag/eval.py --base http://127.0.0.1:8081 --token <ADMIN_JWT> \
      --file bench/rag/questions.jsonl --topk 5 --out bench/rag/results/latest.csv
"""
import argparse
import csv
import json
import os
import sys
import urllib.parse
import urllib.request

import eval_scope

def search(base, token, group_id, question, topk):
    qs = urllib.parse.urlencode({"q": question, "groupId": group_id, "selfQq": eval_scope.account(), "topK": topk})
    req = urllib.request.Request(f"{base}/api/kb/search?{qs}")
    req.add_header("Cookie", f"qqai_token={token}")
    with urllib.request.urlopen(req, timeout=30) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
    return payload.get("data") or []

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8081")
    ap.add_argument("--token", default=os.environ.get("QQAI_TOKEN", ""))
    ap.add_argument("--file", default="bench/rag/questions.jsonl")
    ap.add_argument("--topk", type=int, default=5)
    ap.add_argument("--out", default="bench/rag/results/latest.csv")
    args = ap.parse_args()
    if not os.environ.get("QQAI_SELF_QQ", "").strip():
        ap.error("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    if not args.token:
        print("missing --token or QQAI_TOKEN", file=sys.stderr)
        return 2

    rows = []
    with open(args.file, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    if not rows:
        print("no questions", file=sys.stderr)
        return 2

    results = []
    for item in rows:
        gold = set(item.get("gold_message_ids") or [])
        hits = search(args.base, args.token, item["group_id"], item["question"], args.topk)
        ids = [h.get("messageId") for h in hits]
        rank = next((i + 1 for i, mid in enumerate(ids) if mid in gold), 0)
        results.append({
            "id": item.get("id"),
            "type": item.get("type"),
            "question": item.get("question"),
            "hit": 1 if rank else 0,
            "rank": rank,
            "top_ids": " ".join(str(x) for x in ids[:args.topk]),
            "gold": " ".join(str(x) for x in sorted(gold)),
        })

    recall = sum(r["hit"] for r in results) / len(results)
    mrr = sum((1.0 / r["rank"]) for r in results if r["rank"]) / len(results)
    print(f"questions={len(results)} Recall@{args.topk}={recall:.3f} MRR@{args.topk}={mrr:.3f}")
    by_type = {}
    for r in results:
        t = r["type"] or "unknown"
        by_type.setdefault(t, []).append(r["hit"])
    for t, vals in sorted(by_type.items()):
        print(f"  {t}: n={len(vals)} recall={sum(vals) / len(vals):.3f}")

    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(results[0].keys()))
        writer.writeheader()
        writer.writerows(results)
    summary = {"questions": len(results), "topk": args.topk, "recall": recall, "mrr": mrr}
    with open(os.path.join(os.path.dirname(args.out) or ".", "summary.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    return 0

if __name__ == "__main__":
    sys.exit(main())
