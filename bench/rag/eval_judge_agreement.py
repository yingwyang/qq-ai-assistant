#!/usr/bin/env python3
"""同一批回答上比较两个裁判：平均分差、一致率与二次加权 kappa（标准库）。"""
import argparse
import csv
import json
import os
import random
import sys
from collections import defaultdict

import eval_stats

SCHEMA = "qqai.rag.judge-agreement.v1"


def weighted_kappa(a, b, categories=5):
    if len(a) != len(b) or not a:
        return None
    observed = [[0] * categories for _ in range(categories)]
    rows, cols = [0] * categories, [0] * categories
    for x, y in zip(a, b):
        i, j = int(x) - 1, int(y) - 1
        observed[i][j] += 1
        rows[i] += 1
        cols[j] += 1
    n = len(a)
    numerator = denominator = 0.0
    for i in range(categories):
        for j in range(categories):
            weight = ((i - j) / (categories - 1)) ** 2
            numerator += weight * observed[i][j]
            denominator += weight * rows[i] * cols[j] / n
    return 1.0 if denominator == 0 else 1 - numerator / denominator


def compare_pairs(left, right, resamples=20000, seed=20261218):
    """left/right 为同一批回答的两个评分；0/非法值不用于一致性系数，单列计数。"""
    keys = sorted(set(left) & set(right))
    pairs = [(k, int(left[k]), int(right[k])) for k in keys]
    valid = [(k, x, y) for k, x, y in pairs if 1 <= x <= 5 and 1 <= y <= 5]
    a, b = [x for _, x, _ in valid], [y for _, _, y in valid]
    deltas = [y - x for x, y in zip(a, b)]  # right（复评裁判）− left（参照裁判）
    n = len(valid)
    if not n:
        raise ValueError("没有可比较的有效配对")
    rng = random.Random(seed)
    boot = []
    for _ in range(resamples):
        boot.append(sum(deltas[rng.randrange(n)] for _ in range(n)) / n)
    return {
        "pairs": len(pairs), "validPairs": n,
        "invalidLeft": sum(not (1 <= x <= 5) for _, x, _ in pairs),
        "invalidRight": sum(not (1 <= y <= 5) for _, _, y in pairs),
        "leftMean": round(sum(a) / n, 4), "rightMean": round(sum(b) / n, 4),
        "rightMinusLeftMean": round(sum(deltas) / n, 4),
        "deltaCI95": eval_stats.interval(boot), "resamples": resamples, "seed": seed,
        "exactAgreement": round(sum(x == y for x, y in zip(a, b)) / n, 4),
        "withinOneAgreement": round(sum(abs(x - y) <= 1 for x, y in zip(a, b)) / n, 4),
        "quadraticWeightedKappa": round(weighted_kappa(a, b), 4),
        "scoreCountsLeft": {str(i): a.count(i) for i in range(1, 6)},
        "scoreCountsRight": {str(i): b.count(i) for i in range(1, 6)},
    }


def load_scores(path):
    scores = {}
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            key = (str(row["id"]), row["mode"], int(row["run"]))
            if key in scores:
                raise ValueError(f"重复键: {key}")
            scores[key] = int(row["score"])
    return scores


def load_answers(path):
    rows = {}
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            rows[(str(row["id"]), row["mode"], int(row["run"]))] = row
    return rows


def analyze(primary_path, rejudge_path, resamples=20000, seed=20261218):
    primary, other = load_answers(primary_path), load_answers(rejudge_path)
    mismatched = [k for k in set(primary) & set(other)
                  if primary[k].get("answer_sha256") and other[k].get("answer_sha256")
                  and primary[k]["answer_sha256"] != other[k]["answer_sha256"]]
    if mismatched:
        raise ValueError(f"同一键的回答哈希不同: {mismatched[:3]}")
    a, b = {k: int(v["score"]) for k, v in primary.items()}, {k: int(v["score"]) for k, v in other.items()}
    by_mode = defaultdict(lambda: ({}, {}))
    for k in set(a) & set(b):
        by_mode[k[1]][0][k] = a[k]
        by_mode[k[1]][1][k] = b[k]
    return {
        "schema": SCHEMA, "primaryJudge": sorted({v.get("judge_model", "") for v in primary.values()}),
        "rejudgeJudge": sorted({v.get("judge_model", "") for v in other.values()}),
        "overall": compare_pairs(a, b, resamples, seed),
        "byMode": {m: compare_pairs(x, y, resamples, seed) for m, (x, y) in sorted(by_mode.items())},
        "sameAnswerHashes": True, "deltaDefinition": "rejudge (self) minus primary (independent)",
    }


def render(result):
    head = result["overall"]
    lines = ["### 同一批回答的裁判一致性", "",
             f"参照：`{', '.join(result['primaryJudge'])}`；复评：`{', '.join(result['rejudgeJudge'])}`。"
             "差值定义为复评裁判 − 参照裁判。", "",
             "| 范围 | 配对 | 参照均值 | 复评均值 | 平均分差 [95% CI] | 完全一致 | ±1分内 | 二次加权 kappa |",
             "|---|---:|---:|---:|---|---:|---:|---:|"]
    for name, v in [("总体", head)] + list(result["byMode"].items()):
        ci = v["deltaCI95"]
        lines.append(f"| {name} | {v['validPairs']} | {v['leftMean']:.2f} | {v['rightMean']:.2f} | "
                     f"{v['rightMinusLeftMean']:+.2f} [{ci[0]:+.2f}, {ci[1]:+.2f}] | {v['exactAgreement'] * 100:.1f}% | "
                     f"{v['withinOneAgreement'] * 100:.1f}% | {v['quadraticWeightedKappa']:.3f} |")
    lines += ["", "同一回答回答哈希已核对一致；0 分或非法评分不进入一致性系数，但计入原始错误统计。"]
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--primary", required=True)
    ap.add_argument("--rejudge", required=True)
    ap.add_argument("--out-json", default="")
    ap.add_argument("--out-md", default="")
    ap.add_argument("--resamples", type=int, default=20000)
    ap.add_argument("--seed", type=int, default=20261218)
    args = ap.parse_args()
    try:
        result = analyze(args.primary, args.rejudge, args.resamples, args.seed)
    except (OSError, ValueError, KeyError) as exc:
        print(f"eval_judge_agreement: {exc}", file=sys.stderr)
        return 2
    md = render(result)
    for path, text in ((args.out_json, json.dumps(result, ensure_ascii=False, indent=2) + "\n"), (args.out_md, md)):
        if path:
            os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                f.write(text)
    print(md, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())
