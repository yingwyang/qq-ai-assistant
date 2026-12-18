#!/usr/bin/env python3
"""生成匿名人工盲评表，或合并回收评分与自动裁判对照。原始材料留在忽略目录。"""
import argparse
import csv
import json
import os
import random
import sys

import eval_answer
import eval_judge_agreement as agreement


def select_rows(rows, seed=20261218, per_band=10):
    eligible = [r for r in rows if r.get("answer_status") == "ok" and r.get("answer")]
    rng = random.Random(seed)
    pools = [
        [r for r in eligible if int(r["score"]) in (1, 2)],
        [r for r in eligible if int(r["score"]) == 3],
        [r for r in eligible if int(r["score"]) in (4, 5)],
    ]
    chosen = []
    remaining = []
    for pool in pools:
        items = list(pool)
        rng.shuffle(items)
        chosen.extend(items[:per_band])
        remaining.extend(items[per_band:])
    if len(chosen) < 3 * per_band:
        rng.shuffle(remaining)
        chosen.extend(remaining[:3 * per_band - len(chosen)])
    rng.shuffle(chosen)
    return chosen


def write_sheet(rows, prepared, blind_path, key_path, seed=20261218, per_band=10):
    chosen = select_rows(rows, seed, per_band)
    mapping = []
    os.makedirs(os.path.dirname(blind_path) or ".", exist_ok=True)
    with open(blind_path, "w", encoding="utf-8-sig", newline="") as f:
        fields = ["code", "question", "gold_reference", "answer", "human_score_1_to_5", "critical_error", "citation_unsupported", "notes"]
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for i, row in enumerate(chosen, 1):
            code = f"R-{seed}-{i:02d}"
            item = prepared[str(row["id"])]
            w.writerow({"code": code, "question": item["question"], "gold_reference": item.get("gold_text") or "",
                        "answer": row["answer"], "human_score_1_to_5": "", "critical_error": "",
                        "citation_unsupported": "", "notes": ""})
            mapping.append({"code": code, "id": row["id"], "type": row.get("type", ""), "mode": row["mode"],
                            "run": row["run"], "auto_score": int(row["score"]), "judge_model": row.get("judge_model", ""),
                            "answer_sha256": row.get("answer_sha256") or eval_answer.sha256_text(row["answer"])})
    with open(key_path, "w", encoding="utf-8") as f:
        json.dump({"schema": "qqai.rag.review-key.v1", "seed": seed, "perAutoScoreBand": per_band,
                   "bands": {"low": [1, 2], "mid": [3], "high": [4, 5]}, "records": mapping}, f, ensure_ascii=False, indent=2)
        f.write("\n")
    return mapping


def truthy(value):
    return str(value or "").strip().lower() in ("1", "true", "yes", "y", "是")


def merge(filled_path, key_path):
    with open(key_path, encoding="utf-8") as f:
        key = json.load(f)
    mapping = {m["code"]: m for m in key["records"]}
    auto, human, rows = [], [], []
    with open(filled_path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            code = (row.get("code") or "").strip()
            if code not in mapping:
                raise ValueError(f"未知匿名编号 {code}")
            raw = (row.get("human_score_1_to_5") or "").strip()
            if not raw:
                continue
            score = int(raw)
            if score not in range(1, 6):
                raise ValueError(f"{code} 人评分不在1–5")
            m = mapping[code]
            auto.append(m["auto_score"])
            human.append(score)
            rows.append({"code": code, "autoScore": m["auto_score"], "humanScore": score,
                         "criticalError": truthy(row.get("critical_error")),
                         "citationUnsupported": truthy(row.get("citation_unsupported"))})
    summary = {"schema": "qqai.rag.human-review.v1", "expected": len(mapping), "completed": len(rows),
               "status": "complete" if len(rows) == len(mapping) else ("pending_human" if not rows else "partial")}
    if rows:
        deltas = [h - a for a, h in zip(auto, human)]
        summary.update({
            "autoMean": round(sum(auto) / len(auto), 4), "humanMean": round(sum(human) / len(human), 4),
            "meanHumanMinusAuto": round(sum(deltas) / len(deltas), 4),
            "exactAgreement": round(sum(a == h for a, h in zip(auto, human)) / len(rows), 4),
            "withinOneAgreement": round(sum(abs(d - 0) <= 1 for d in deltas) / len(rows), 4),
            "quadraticWeightedKappa": round(agreement.weighted_kappa(auto, human), 4),
            "criticalErrors": sum(r["criticalError"] for r in rows),
            "citationUnsupported": sum(r["citationUnsupported"] for r in rows), "rows": rows,
        })
    return summary


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--answers", help="主实验评分 CSV")
    ap.add_argument("--prepared", help="对应快照 contexts.jsonl")
    ap.add_argument("--blind-out", help="匿名待评 CSV")
    ap.add_argument("--key-out", help="隐藏映射 JSON（不要交给评审者）")
    ap.add_argument("--seed", type=int, default=20261218)
    ap.add_argument("--per-band", type=int, default=10)
    ap.add_argument("--filled", help="已回收的盲评 CSV；提供时执行合并统计")
    ap.add_argument("--key", help="make 阶段生成的隐藏映射")
    ap.add_argument("--out-json", default="")
    args = ap.parse_args()
    try:
        if args.filled:
            if not args.key:
                raise ValueError("--filled 需要 --key")
            summary = merge(args.filled, args.key)
        else:
            if not all((args.answers, args.prepared, args.blind_out, args.key_out)):
                raise ValueError("生成盲评表需要 --answers --prepared --blind-out --key-out")
            with open(args.answers, encoding="utf-8-sig", newline="") as f:
                rows = list(csv.DictReader(f))
            with open(args.prepared, encoding="utf-8") as f:
                prepared = {str(json.loads(line)["id"]): json.loads(line) for line in f if line.strip()}
            mapping = write_sheet(rows, prepared, args.blind_out, args.key_out, args.seed, args.per_band)
            summary = {"schema": "qqai.rag.review-key.v1", "selected": len(mapping), "blindOut": args.blind_out, "keyOut": args.key_out}
        if args.out_json:
            os.makedirs(os.path.dirname(args.out_json) or ".", exist_ok=True)
            with open(args.out_json, "w", encoding="utf-8") as f:
                json.dump(summary, f, ensure_ascii=False, indent=2)
                f.write("\n")
        print(json.dumps(summary, ensure_ascii=False, indent=2))
        return 0
    except (OSError, ValueError, KeyError) as exc:
        print(f"eval_review: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
