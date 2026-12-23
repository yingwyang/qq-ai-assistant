#!/usr/bin/env python3
"""只读衡量邻域扩展的「证据覆盖」收益，不调用生成模型。

对 100 题逐题请求真实 /api/kb/search?neighbors=true：
  anchorRecall  : 原 Top-K 锚点是否直接包含 gold（与检索排名评测同口径）
  evidenceRecall: 锚点 + 去重后的同群邻域是否包含 gold（可用证据覆盖率）
二者差值表示仅作为邻域背景被带入的 gold 题数；它是证据召回指标，不冒充排序 Recall@K。

用法：
  python bench/rag/eval_neighbors.py --token <ADMIN_JWT> \
      --out-json bench/rag/results/neighbor-coverage-100.json \
      --out-csv bench/rag/results/neighbor-coverage-100.csv
"""
import argparse
import csv
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

import eval_scope


def flatten_evidence(hits):
    """锚点先按原排名，再追加去重邻域；返回 [(messageId, content)]，与生产提示词顺序一致。"""
    evidence, seen = [], set()
    for h in hits:
        mid = h.get("messageId")
        if mid not in seen:
            seen.add(mid)
            evidence.append((mid, h.get("content") or ""))
    for h in hits:
        for n in h.get("neighbors") or []:
            nid = n.get("messageId")
            if nid not in seen:
                seen.add(nid)
                evidence.append((nid, n.get("content") or ""))
    return evidence


def search(base, token, group_id, question, topk):
    qs = urllib.parse.urlencode({"q": question, "groupId": group_id, "selfQq": eval_scope.account(), "topK": topk, "neighbors": "true"})
    req = urllib.request.Request(f"{base}/api/kb/search?{qs}")
    req.add_header("Cookie", f"qqai_token={token}")
    with urllib.request.urlopen(req, timeout=30) as resp:
        return (json.loads(resp.read().decode("utf-8")).get("data") or [])


def collect(items, search_fn, topk=5):
    rows = []
    for item in items:
        gold = set(int(x) for x in (item.get("gold_message_ids") or []))
        hits = search_fn(item["group_id"], item["question"], topk)
        anchors = [h.get("messageId") for h in hits]
        evidence = flatten_evidence(hits)
        evidence_ids = [mid for mid, _ in evidence]
        anchor_hit = any(mid in gold for mid in anchors)
        evidence_hit = any(mid in gold for mid in evidence_ids)
        rows.append({
            "id": item.get("id"),
            "type": item.get("type") or "",
            "question": item.get("question") or "",
            "anchor_hit": int(anchor_hit),
            "evidence_hit": int(evidence_hit),
            "rescued_by_neighbor": int(evidence_hit and not anchor_hit),
            "anchor_count": len(anchors),
            "evidence_count": len(evidence_ids),
            "new_neighbor_count": len(evidence_ids) - len(anchors),
            "evidence_chars": sum(len(text) for _, text in evidence),
            "anchor_ids": " ".join(str(x) for x in anchors),
            "evidence_ids": " ".join(str(x) for x in evidence_ids),
            "gold": " ".join(str(x) for x in sorted(gold)),
        })
    return rows


def summarize(rows, topk):
    n = len(rows)
    if n == 0:
        raise ValueError("没有评测结果")
    anchor_hits = sum(r["anchor_hit"] for r in rows)
    evidence_hits = sum(r["evidence_hit"] for r in rows)
    rescued = [r for r in rows if r["rescued_by_neighbor"]]
    by_type = {}
    for t in sorted({r["type"] or "unknown" for r in rows}):
        group = [r for r in rows if (r["type"] or "unknown") == t]
        by_type[t] = {
            "n": len(group),
            "anchorHits": sum(r["anchor_hit"] for r in group),
            "evidenceHits": sum(r["evidence_hit"] for r in group),
            "rescuedByNeighbor": sum(r["rescued_by_neighbor"] for r in group),
        }
    return {
        "schema": "qqai.rag.neighbor-coverage.v1",
        "topK": topk,
        "questions": n,
        "anchorHits": anchor_hits,
        "anchorRecall": round(anchor_hits / n, 4),
        "evidenceHits": evidence_hits,
        "evidenceRecall": round(evidence_hits / n, 4),
        "rescuedByNeighborhood": len(rescued),
        "rescuedIds": [r["id"] for r in rescued],
        "coverageGain": round((evidence_hits - anchor_hits) / n, 4),
        "avgEvidenceItems": round(sum(r["evidence_count"] for r in rows) / n, 3),
        "avgNewNeighborItems": round(sum(r["new_neighbor_count"] for r in rows) / n, 3),
        "avgEvidenceChars": round(sum(r["evidence_chars"] for r in rows) / n, 1),
        "maxEvidenceChars": max(r["evidence_chars"] for r in rows),
        "byType": by_type,
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--base", default="http://127.0.0.1:8081")
    ap.add_argument("--token", default=os.environ.get("QQAI_TOKEN", ""))
    ap.add_argument("--file", default="bench/rag/questions.jsonl")
    ap.add_argument("--topk", type=int, default=5)
    ap.add_argument("--out-json", default="bench/rag/results/neighbor-coverage-100.json")
    ap.add_argument("--out-csv", default="bench/rag/results/neighbor-coverage-100.csv")
    args = ap.parse_args()
    if not os.environ.get("QQAI_SELF_QQ", "").strip():
        ap.error("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    if not args.token:
        print("missing --token or QQAI_TOKEN", file=sys.stderr)
        return 2
    if args.topk < 1:
        print("--topk 必须 >= 1", file=sys.stderr)
        return 2
    try:
        with open(args.file, encoding="utf-8") as f:
            items = [json.loads(line) for line in f if line.strip()]
        rows = collect(items, lambda gid, q, k: search(args.base, args.token, gid, q, k), args.topk)
        summary = summarize(rows, args.topk)
    except (OSError, ValueError, KeyError, urllib.error.URLError) as exc:
        print(f"eval_neighbors: {exc}", file=sys.stderr)
        return 2
    for target in (args.out_json, args.out_csv):
        if target:
            os.makedirs(os.path.dirname(target) or ".", exist_ok=True)
    if args.out_json:
        with open(args.out_json, "w", encoding="utf-8") as f:
            json.dump(summary, f, ensure_ascii=False, indent=2)
            f.write("\n")
    if args.out_csv:
        with open(args.out_csv, "w", encoding="utf-8-sig", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
            writer.writeheader()
            writer.writerows(rows)
    print(json.dumps({k: summary[k] for k in (
        "questions", "topK", "anchorRecall", "evidenceRecall", "rescuedByNeighborhood",
        "rescuedIds", "avgEvidenceItems", "avgNewNeighborItems", "avgEvidenceChars", "maxEvidenceChars")},
        ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
