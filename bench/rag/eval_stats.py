#!/usr/bin/env python3
"""对 RAG 答案评分 CSV 做可复现的不确定性与配对差异分析（仅 Python 标准库）。

输入沿用 eval_answer.py 的列：id / type / mode / score，可带 run、answer_model、
judge_model。score=0 表示作答或裁判失败，按保守口径保留在均值中并单独计数；不做
静默剔除。同一题同一模式若有多轮 run，先在题内聚合再按题 bootstrap，避免把重复
采样误当成独立样本放大置信区间。

用法：
  python bench/rag/eval_stats.py --file bench/rag/results/answer-eval-100-v2.csv \
      --reference rag --out-json bench/rag/results/answer-eval-100-v2.stats.json \
      --out-md bench/rag/results/answer-eval-100-v2.stats.md
"""
import argparse
import csv
import json
import math
import os
import random
import sys
from collections import defaultdict


SCHEMA = "qqai.rag.eval-stats.v1"


def percentile(sorted_values, probability):
    """线性插值分位数；输入必须已升序。"""
    if not sorted_values:
        return None
    if len(sorted_values) == 1:
        return float(sorted_values[0])
    pos = (len(sorted_values) - 1) * probability
    low = int(math.floor(pos))
    high = int(math.ceil(pos))
    if low == high:
        return float(sorted_values[low])
    weight = pos - low
    return float(sorted_values[low] * (1 - weight) + sorted_values[high] * weight)


def load_rows(path):
    rows = []
    with open(path, encoding="utf-8-sig", newline="") as f:
        for line_no, raw in enumerate(csv.DictReader(f), start=2):
            question_id = (raw.get("id") or "").strip()
            mode = (raw.get("mode") or "").strip()
            if not question_id or not mode:
                raise ValueError(f"第 {line_no} 行缺少 id/mode")
            run_raw = (raw.get("run") or "0").strip()
            score_raw = (raw.get("score") or "").strip()
            try:
                run = int(run_raw)
                score = int(score_raw)
            except ValueError as exc:
                raise ValueError(f"第 {line_no} 行 run/score 非整数") from exc
            rows.append({
                "id": question_id,
                "type": (raw.get("type") or "").strip(),
                "mode": mode,
                "run": run,
                "score": score,
                "question": (raw.get("question") or "").strip(),
            })
    if not rows:
        raise ValueError("评分 CSV 没有数据行")
    return rows


def aggregate_questions(rows):
    """返回 {mode: {question_id: {"scores": [...], "type": str}}}，并检查重复样本。"""
    seen = set()
    grouped = defaultdict(lambda: defaultdict(lambda: {"scores": [], "type": ""}))
    for row in rows:
        key = (row["mode"], row["id"], row["run"])
        if key in seen:
            raise ValueError(f"重复评分记录：mode={row['mode']} id={row['id']} run={row['run']}")
        seen.add(key)
        bucket = grouped[row["mode"]][row["id"]]
        bucket["scores"].append(row["score"])
        bucket["type"] = bucket["type"] or row["type"]
    return grouped


def summarize_mode(items):
    ids = sorted(items)
    scores = []
    good_rates = []
    within_stds = []
    ranges = []
    repeated = []
    errors = 0
    observations = 0
    for qid in ids:
        bucket = items[qid]
        observations += len(bucket["scores"])
        errors += sum(1 for s in bucket["scores"] if s == 0 or s < 1 or s > 5)
        scores.append(sum(bucket["scores"]) / len(bucket["scores"]))
        good_rates.append(sum(1 for s in bucket["scores"] if s >= 4) / len(bucket["scores"]))
        mean = scores[-1]
        within_stds.append(math.sqrt(sum((s - mean) ** 2 for s in bucket["scores"]) / len(bucket["scores"])))
        spread = max(bucket["scores"]) - min(bucket["scores"])
        ranges.append(spread)
        if spread > 0:
            repeated.append(qid)
    return {
        "question_ids": ids,
        "score": scores,
        "good": good_rates,
        "n": len(ids),
        "observations": observations,
        "errors": errors,
        "withinStd": within_stds,
        "ranges": ranges,
        "unstableIds": repeated,
    }


def bootstrap_indices(n, samples, rng):
    return [[rng.randrange(n) for _ in range(n)] for _ in range(samples)]


def interval(values):
    ordered = sorted(values)
    return [round(percentile(ordered, 0.025), 4), round(percentile(ordered, 0.975), 4)]


def mode_report(stat, resamples, rng):
    n = stat["n"]
    indices = bootstrap_indices(n, resamples, rng)
    score_means = [sum(stat["score"][i] for i in idx) / n for idx in indices]
    good_means = [sum(stat["good"][i] for i in idx) / n for idx in indices]
    return {
        "n": n,
        "observations": stat["observations"],
        "errors": stat["errors"],
        "meanScore": round(sum(stat["score"]) / n, 4),
        "scoreCI95": interval(score_means),
        "goodRate": round(sum(stat["good"]) / n, 4),
        "goodRateCI95": interval(good_means),
        "repeatability": {
            "observationsPerQuestion": round(stat["observations"] / n, 3),
            "meanWithinQuestionStd": round(sum(stat["withinStd"]) / n, 4),
            "maxWithinQuestionRange": max(stat["ranges"]),
            "questionsWithRangeGte2": sum(1 for r in stat["ranges"] if r >= 2),
            "unstableQuestionIds": stat["unstableIds"],
        },
    }


def paired_comparison(mode, stat, ref_name, ref, resamples, permutations, rng, alpha):
    ref_index = {qid: i for i, qid in enumerate(ref["question_ids"])}
    deltas = []
    good_deltas = []
    for i, qid in enumerate(stat["question_ids"]):
        j = ref_index.get(qid)
        if j is None:
            continue
        deltas.append(stat["score"][i] - ref["score"][j])
        good_deltas.append(stat["good"][i] - ref["good"][j])
    n = len(deltas)
    if n == 0:
        return None
    observed = sum(deltas) / n
    observed_good = sum(good_deltas) / n
    indices = bootstrap_indices(n, resamples, rng)
    boot_mean = [sum(deltas[i] for i in idx) / n for idx in indices]
    boot_good = [sum(good_deltas[i] for i in idx) / n for idx in indices]
    # 对均值的配对符号翻转随机化检验；零差异题不贡献统计量。
    nonzero = [d for d in deltas if d != 0]
    extreme = 0
    if nonzero:
        observed_abs = abs(sum(nonzero))
        for _ in range(permutations):
            perm_sum = sum(d if rng.random() < 0.5 else -d for d in nonzero)
            if abs(perm_sum) >= observed_abs:
                extreme += 1
        p_value = (extreme + 1) / (permutations + 1)
    else:
        p_value = 1.0
    return {
        "mode": mode,
        "reference": ref_name,
        "pairedQuestions": n,
        "meanDelta": round(observed, 4),
        "meanDeltaCI95": interval(boot_mean),
        "randomizationP": round(p_value, 6),
        "alpha": alpha,
        "meanDeltaExcludesZero": interval(boot_mean)[0] > 0 or interval(boot_mean)[1] < 0,
        "goodRateDelta": round(observed_good, 4),
        "goodRateDeltaCI95": interval(boot_good),
    }


def analyze(rows, reference="rag", resamples=20000, permutations=20000, seed=20261217, alpha=0.05):
    if resamples < 100 or permutations < 100:
        raise ValueError("resamples/permutations 至少 100 才能给出有意义的区间")
    grouped = aggregate_questions(rows)
    if reference not in grouped:
        raise ValueError(f"reference={reference!r} 不在评分 CSV 中：{sorted(grouped)}")
    preferred = ["none", "full", "rag"]
    modes = [m for m in preferred if m in grouped] + sorted(m for m in grouped if m not in preferred)
    stats = {mode: summarize_mode(grouped[mode]) for mode in modes}
    rng = random.Random(seed)
    mode_stats = {mode: mode_report(stats[mode], resamples, rng) for mode in modes}
    comparisons = []
    for mode in modes:
        if mode == reference:
            continue
        comp = paired_comparison(mode, stats[mode], reference, stats[reference],
                                 resamples, permutations, rng, alpha)
        if comp is not None:
            comparisons.append(comp)
    return {
        "schema": SCHEMA,
        "rows": len(rows),
        "resamples": resamples,
        "permutations": permutations,
        "seed": seed,
        "confidence": 0.95,
        "reference": reference,
        "errorsIncludedAsZero": True,
        "modes": mode_stats,
        "comparisons": comparisons,
    }


def render_markdown(result, source_name):
    lines = [
        "### RAG 评分不确定性与配对比较",
        "",
        f"数据：`{source_name}`；{result['rows']} 条观测；bootstrap {result['resamples']} 次、"
        f"配对随机化 {result['permutations']} 次，seed `{result['seed']}`，"
        "95% 百分位置信区间。`score=0` 为失败，按 0 分计入均值并单独报告。",
        "",
        "| 方案 | 题数 n | 观测/失败 | 平均分 | 平均分 95% CI | 良好率 | 良好率 95% CI | 题内重复标准差 | 分数跨度≥2题数 |",
        "|---|---:|---:|---:|---|---:|---|---:|---:|",
    ]
    for mode, s in result["modes"].items():
        ci = s["scoreCI95"]
        gci = s["goodRateCI95"]
        lines.append(
            f"| {mode} | {s['n']} | {s['observations']}/{s['errors']} | {s['meanScore']:.2f} | "
            f"[{ci[0]:.2f}, {ci[1]:.2f}] | {s['goodRate'] * 100:.1f}% | [{gci[0] * 100:.1f}%, {gci[1] * 100:.1f}%] | "
            f"{s['repeatability']['meanWithinQuestionStd']:.3f} | {s['repeatability']['questionsWithRangeGte2']} |"
        )
    if result["comparisons"]:
        ref = result["reference"]
        lines += [
            "",
            f"以 `{ref}` 为参照的**同题配对**差异（正值表示该方案更高）：",
            "",
            "| 方案 - 参照 | 配对数 | 平均分差 | 平均分差 95% CI | 随机化 p | 良好率差 | 良好率差 95% CI |",
            "|---|---:|---:|---|---:|---:|---|",
        ]
        for c in result["comparisons"]:
            ci = c["meanDeltaCI95"]
            gci = c["goodRateDeltaCI95"]
            lines.append(
                f"| {c['mode']} - {c['reference']} | {c['pairedQuestions']} | {c['meanDelta']:+.2f} | "
                f"[{ci[0]:+.2f}, {ci[1]:+.2f}] | {c['randomizationP']:.5f} | {c['goodRateDelta'] * 100:+.1f}% | "
                f"[{gci[0] * 100:+.1f}%, {gci[1] * 100:+.1f}%] |"
            )
        lines += [
            "",
            "> 区间只描述这批评测题上的抽样稳定性，不消除裁判模型偏差；配对检验假设题目间独立、"
            "差值在零假设下可交换。带 `run` 的多次采样会先在每题内求均值再按题重采样，避免把同题重复误作独立样本。",
        ]
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--file", default="bench/rag/results/answer-eval-100-v2.csv")
    ap.add_argument("--reference", default="rag")
    ap.add_argument("--resamples", type=int, default=20000)
    ap.add_argument("--permutations", type=int, default=20000)
    ap.add_argument("--seed", type=int, default=20261217)
    ap.add_argument("--alpha", type=float, default=0.05)
    ap.add_argument("--out-json", default="")
    ap.add_argument("--out-md", default="")
    args = ap.parse_args()
    try:
        rows = load_rows(args.file)
        result = analyze(rows, args.reference, args.resamples, args.permutations, args.seed, args.alpha)
    except (OSError, ValueError) as exc:
        print(f"eval_stats: {exc}", file=sys.stderr)
        return 2
    result["input"] = os.path.basename(args.file)
    md = render_markdown(result, os.path.basename(args.file))
    for target, content in ((args.out_json, json.dumps(result, ensure_ascii=False, indent=2) + "\n"),
                            (args.out_md, md)):
        if target:
            os.makedirs(os.path.dirname(target) or ".", exist_ok=True)
            with open(target, "w", encoding="utf-8") as f:
                f.write(content)
    print(md, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())
