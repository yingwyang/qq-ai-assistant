#!/usr/bin/env python3
"""根据评测产物生成论文用图（PNG）：检索指标、答案质量、检索延迟。"""
import csv
import json
import os
import statistics

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
RESULTS = os.path.join(REPO, "bench/rag/results")
OUT = os.path.join(REPO, "doc/assets/rag")

plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "DejaVu Sans"]
plt.rcParams["axes.unicode_minus"] = False


def lib():
    os.makedirs(OUT, exist_ok=True)


def chart_retrieval():
    kw = json.load(open(os.path.join(RESULTS, "summary-100-keyword.json"), encoding="utf-8"))
    hy = json.load(open(os.path.join(RESULTS, "summary-100-hybrid.json"), encoding="utf-8"))
    labels = ["Recall@5", "MRR@5"]
    kw_v = [kw["recall"], kw["mrr"]]
    hy_v = [hy["recall"], hy["mrr"]]
    x = range(len(labels))
    fig, ax = plt.subplots(figsize=(6, 3.8), dpi=150)
    w = 0.35
    b1 = ax.bar([i - w / 2 for i in x], kw_v, w, label="纯关键词", color="#9aa5b1")
    b2 = ax.bar([i + w / 2 for i in x], hy_v, w, label="混合检索", color="#4f46e5")
    for bars in (b1, b2):
        for b in bars:
            ax.text(b.get_x() + b.get_width() / 2, b.get_height() + 0.015,
                    f"{b.get_height():.3f}", ha="center", va="bottom", fontsize=9)
    ax.set_xticks(list(x))
    ax.set_xticklabels(labels)
    ax.set_ylim(0, 1.05)
    ax.set_ylabel("指标值")
    ax.set_title("图 5-1 检索指标对比（100 题）")
    ax.legend(loc="lower right")
    ax.grid(axis="y", alpha=0.3)
    fig.tight_layout()
    fig.savefig(os.path.join(OUT, "fig5-1-retrieval.png"))
    plt.close(fig)


def chart_answer():
    path = os.path.join(RESULTS, "answer-eval-100-v2.csv")
    if not os.path.exists(path):
        path = os.path.join(RESULTS, "answer-eval-100.csv")
    if not os.path.exists(path):
        return
    scores = {}
    with open(path, encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            scores.setdefault(row["mode"], []).append(int(row["score"]))
    order = ["none", "full", "rag"]
    names = {"none": "无检索", "full": "全量拼接", "rag": "RAG"}
    avg = [statistics.mean(scores.get(m, [0])) for m in order]
    good = [sum(1 for v in scores.get(m, []) if v >= 4) / max(1, len(scores.get(m, []))) * 5 for m in order]
    x = range(len(order))
    fig, ax = plt.subplots(figsize=(6, 3.8), dpi=150)
    w = 0.35
    b1 = ax.bar([i - w / 2 for i in x], avg, w, label="平均分（1–5）", color="#4f46e5")
    b2 = ax.bar([i + w / 2 for i in x], good, w, label="良好率×5", color="#10b981")
    for bars in (b1, b2):
        for b in bars:
            ax.text(b.get_x() + b.get_width() / 2, b.get_height() + 0.08,
                    f"{b.get_height():.2f}", ha="center", va="bottom", fontsize=9)
    ax.set_xticks(list(x))
    ax.set_xticklabels([names[m] for m in order])
    ax.set_ylim(0, 5.6)
    ax.set_ylabel("分值")
    ax.set_title("图 5-2 三种方案的答案质量（100 题）")
    ax.legend(loc="upper left")
    ax.grid(axis="y", alpha=0.3)
    fig.tight_layout()
    fig.savefig(os.path.join(OUT, "fig5-2-answer-quality.png"))
    plt.close(fig)


def chart_latency():
    path = os.path.join(RESULTS, "latency.csv")
    if not os.path.exists(path):
        return
    means = []
    with open(path, encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            means.append(float(row["mean_ms"]))
    if not means:
        return
    fig, ax = plt.subplots(figsize=(6, 3.8), dpi=150)
    ax.hist(means, bins=20, color="#4f46e5", alpha=0.85, edgecolor="white")
    ax.set_xlabel("单题检索平均耗时（ms，3 次采样）")
    ax.set_ylabel("题目数")
    ax.set_title("图 5-3 混合检索耗时分布（100 题）")
    ax.grid(axis="y", alpha=0.3)
    fig.tight_layout()
    fig.savefig(os.path.join(OUT, "fig5-3-latency.png"))
    plt.close(fig)


if __name__ == "__main__":
    lib()
    chart_retrieval()
    chart_answer()
    chart_latency()
    print("charts written to", OUT)
