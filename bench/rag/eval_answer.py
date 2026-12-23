#!/usr/bin/env python3
"""三组对照评测（答案质量）：no-retrieval / full-context / RAG。

需要：
  - AstrBot 在 127.0.0.1:6185；ASTRBOT_TOKEN 从 backend/.env 读取
  - 后端 8081 + ADMIN JWT（--token 或 QQAI_TOKEN），用于 /api/kb/search
  - MySQL 客户端（路径可用 --mysql 指定）读取 gold 原文与当天群消息

用法：
  python bench/rag/eval_answer.py --token <ADMIN_JWT> --limit 20 --out bench/rag/results/answer-eval.csv
"""
import argparse
import concurrent.futures
import csv
import hashlib
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request

import eval_scope

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MYSQL = r"D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe"
DEFAULT_MODEL = "opencodego/deepseek-v4.1-flash"
DEFAULT_JUDGE = "opencodego/gpt-6-luna"
PREPARED_MODES = ("none", "full", "rag", "rag_plain")
# AstrBot 4.28 在所选上游失败后可能回落到失效的默认源，并把非答案文本作为普通
# 流式分片返回。它们是传输/提供方故障，不能当作待评回答或裁判 JSON。
FAILURE_PREFIXES = (
    "LLM 请求失败",
    "# 特殊情况处理（按优先级从上到下判断）",
)


def sha256_text(value):
    return hashlib.sha256((value or "").encode("utf-8")).hexdigest()


class ProviderReplyError(RuntimeError):
    """上游没有返回可用文本（含 AstrBot 回落到无效默认源后的文本）。"""


def is_provider_failure(text):
    value = (text or "").lstrip("\ufeff \t\r\n")
    if not value:
        return True
    if value.startswith(FAILURE_PREFIXES):
        return True
    return "未找到指定的提供商" in value or "All chat models failed" in value


def load_env():
    env = {}
    path = os.path.join(REPO, "backend", ".env")
    with open(path, encoding="utf-8") as f:
        for line in f:
            m = re.match(r"\s*([A-Z_]+)\s*=\s*(.*)", line)
            if m:
                env[m.group(1)] = m.group(2).strip()
    return env


ENV = load_env()


def mysql(sql):
    e = dict(os.environ)
    e["MYSQL_PWD"] = ENV.get("DB_PASSWORD", "")
    proc = subprocess.run(
        [MYSQL, "--host=127.0.0.1", "--user=root", "--default-character-set=utf8mb4",
         "-D", "qq_chat", "-N", "-B", "-e", sql],
        env=e, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode("utf-8", "replace"))
    return proc.stdout.decode("utf-8", "replace").strip()


def parse_model_ref(model_ref):
    """把 `provider/model` 拆成 AstrBot 的 selected_provider / selected_model。"""
    provider, sep, model = (model_ref or "").strip().partition("/")
    if not sep or not provider or not model:
        raise ValueError("模型引用必须形如 provider/model")
    return provider, model


def astrbot_chat(prompt, timeout=120, model_ref=DEFAULT_MODEL):
    provider, model_name = parse_model_ref(model_ref)
    token = ENV.get("ASTRBOT_TOKEN", "")
    body = json.dumps({
        "username": "bench",
        "session_id": "qqai-bench-" + str(time.time_ns()),
        "message": prompt,
        "enable_streaming": False,
        "flags": {"enable_streaming": False, "enable_reasoning": False},
        # AstrBot provider 实例 id 是配置里的完整 `来源/模型`，不是来源名。
        # 例如 opencodego/deepseek-v4.1-flash；只传 opencodego 会被回退到默认源。
        "selected_provider": model_ref.strip(),
        "selected_model": model_name,
    }).encode("utf-8")
    req = urllib.request.Request("http://127.0.0.1:6185/api/v1/chat", data=body)
    req.add_header("Content-Type", "application/json")
    req.add_header("X-API-Key", token)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", "replace")
    out = []
    for line in raw.splitlines():
        line = line.strip()
        if not line.startswith("data:"):
            continue
        payload = line[5:].strip()
        if not payload or payload == "[DONE]":
            continue
        try:
            obj = json.loads(payload)
        except Exception:
            continue
        if obj.get("type") == "plain" and obj.get("data"):
            out.append(str(obj["data"]))
    return "".join(out).strip()


def checked_chat(prompt, timeout=120, model_ref=DEFAULT_MODEL):
    result = astrbot_chat(prompt, timeout=timeout, model_ref=model_ref)
    if is_provider_failure(result):
        raise ProviderReplyError("AstrBot/provider returned no usable answer")
    return result


def kb_context(base, token, group_id, question, topk=5):
    # 与网页聊天生成链路一致：Top-K 锚点加同群前后邻域；评测排名仍按锚点 messageId。
    qs = urllib.parse.urlencode({"q": question, "groupId": group_id, "selfQq": eval_scope.account(), "topK": topk, "neighbors": "true"})
    req = urllib.request.Request(f"{base}/api/kb/search?{qs}")
    req.add_header("Cookie", f"qqai_token={token}")
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = json.loads(resp.read().decode("utf-8")).get("data") or []
    if not data:
        return "（没有检索到相关群记录）"
    # 服务返回带 neighbors 的锚点；所有锚点先按排名占 1..K，再追加去重邻域，模拟
    # KbNeighborhoodExpander.flattenEvidence，保持与生产提示词相同的编号顺序。
    evidence, seen = [], set()
    for h in data:
        if h.get("messageId") not in seen:
            seen.add(h.get("messageId"))
            evidence.append((h.get("sender"), h.get("content")))
    for h in data:
        for n in h.get("neighbors") or []:
            if n.get("messageId") not in seen:
                seen.add(n.get("messageId"))
                evidence.append((n.get("sender"), n.get("content")))
    return "\n".join(f"[{i + 1}] {sender}: {content}" for i, (sender, content) in enumerate(evidence))


def gold_text(group_id, ids):
    if not ids:
        return ""
    sql = "SELECT id, LEFT(REPLACE(REPLACE(content,'\\t',' '),'\\n',' '),300) FROM messages WHERE id IN (%s)" % ",".join(str(int(x)) for x in ids)
    sql += " AND " + eval_scope.visible_messages(group_id)
    rows = []
    for line in mysql(sql).splitlines():
        parts = line.split("\t", 1)
        if len(parts) == 2:
            rows.append(f"[{parts[0]}] {parts[1]}")
    if len(rows) != len(set(map(int, ids))):
        raise ValueError("参考消息与所选群、接收账号或可见状态不匹配")
    return "\n".join(rows)


def full_context(group_id, ids):
    if not ids:
        return ""
    visible = eval_scope.visible_messages(group_id)
    date = mysql(f"SELECT DATE(send_time) FROM messages WHERE id={int(ids[0])} AND {visible}")
    if not date:
        return ""
    sql = ("SELECT user_nickname, REPLACE(REPLACE(content,'\\t',' '),'\\n',' ') FROM messages "
           f"WHERE {visible} AND DATE(send_time)='{date}' "
           "AND message_type IN ('TEXT','AT','REPLY','APP') "
           "AND content NOT LIKE '/images/%' AND content NOT LIKE '/uploads/%' ORDER BY send_time, id")
    lines = mysql(sql).splitlines()
    text = "\n".join(lines)
    if len(text) > 12000:
        text = text[:6000] + "\n...(中间省略)...\n" + text[-6000:]
    return text


def ask_with_context(question, context, bounded=True, answer_model=DEFAULT_MODEL):
    if bounded:
        prompt = ("你是 QQ 群聊助手。仅根据下面给出的群聊记录回答问题；记录里没有相关内容就明确说"
                  "“群记录里没有相关内容”。回答简洁，可用 [n] 标注引用编号。\n\n[群聊记录]\n"
                  + context + "\n\n[问题]\n" + question)
    else:
        prompt = "你是 QQ 群聊助手，请直接、简洁地回答下面的问题。\n\n[问题]\n" + question
    return checked_chat(prompt, model_ref=answer_model)


def judge(question, gold, answer, judge_model=DEFAULT_MODEL):
    prompt = ("你是严格但公平的评分员。根据参考答案判断待评回答是否正确（1-5 分）："
              "5=完全正确且关键信息一致；4=基本正确；3=部分正确；2=大部分错误；1=错误或答非所问。"
              "只输出一个 JSON：{\"score\": 数字}。\n\n"
              f"[问题]\n{question}\n\n[参考答案]\n{gold}\n\n[待评回答]\n{answer}")
    for _ in range(2):
        try:
            raw = checked_chat(prompt, timeout=90, model_ref=judge_model)
            m = re.search(r'"score"\s*:\s*([1-5])', raw)
            if m:
                return int(m.group(1))
            m = re.search(r"\b([1-5])\b", raw) if len(raw) <= 80 else None
            if m:
                return int(m.group(1))
        except Exception:
            time.sleep(2)
    return 0


def run_one(item, mode, base, token, run=0, answer_model=DEFAULT_MODEL, judge_model=DEFAULT_MODEL):
    q = item["question"]
    gid = item["group_id"]
    gold_ids = item.get("gold_message_ids") or []
    try:
        gold = gold_text(gid, gold_ids)
        if mode == "none":
            ans = ask_with_context(q, "", bounded=False, answer_model=answer_model)
        elif mode == "full":
            ans = ask_with_context(q, full_context(gid, gold_ids), bounded=True, answer_model=answer_model)
        else:
            ans = ask_with_context(q, kb_context(base, token, gid, q), bounded=True, answer_model=answer_model)
        score = judge(q, gold, ans, judge_model=judge_model) if ans else 0
        return {"id": item.get("id"), "type": item.get("type"), "mode": mode,
                "run": run, "score": score, "answer": (ans or "")[:500],
                "answer_model": answer_model, "judge_model": judge_model}
    except Exception as e:
        return {"id": item.get("id"), "type": item.get("type"), "mode": mode,
                "run": run, "score": 0, "answer": "ERROR: " + str(e)[:300],
                "answer_model": answer_model, "judge_model": judge_model}


def call_with_retry(fn, attempts=3, backoff=1.0):
    """有限重试模型调用；最终失败向上抛出，由调用者记录为显式错误而不是空答案。"""
    last = None
    for i in range(max(1, attempts)):
        try:
            return fn()
        except Exception as exc:
            last = exc
            if i + 1 < attempts:
                time.sleep(backoff * (i + 1))
    raise last


PREPARED_FIELDS = [
    "id", "type", "mode", "run", "score", "answer", "answer_chars", "answer_sha256",
    "context_sha256", "answer_status", "judge_status", "error_type",
    "answer_latency_ms", "judge_latency_ms", "answer_model", "judge_model",
]


def run_prepared_one(item, mode, run, answer_model, judge_model, attempts=3):
    """只从冻结输入作答，再由指定裁判评分；完整回答不截断，异常分类可见。"""
    q = item["question"]
    contexts = item.get("contexts") or {}
    row = {
        "id": item["id"], "type": item.get("type") or "", "mode": mode, "run": run,
        "score": 0, "answer": "", "answer_chars": 0, "answer_sha256": sha256_text(""),
        "context_sha256": sha256_text(""), "answer_status": "not_run", "judge_status": "not_run",
        "error_type": "", "answer_latency_ms": 0, "judge_latency_ms": 0,
        "answer_model": answer_model, "judge_model": judge_model,
    }
    try:
        if mode not in PREPARED_MODES:
            raise ValueError(f"prepared 不支持模式 {mode}")
        context = "" if mode == "none" else contexts.get(mode)
        if context is None:
            raise ValueError(f"快照缺少 {mode} 上下文")
        row["context_sha256"] = sha256_text(context)
        started = time.perf_counter()
        answer = call_with_retry(
            lambda: ask_with_context(q, context, bounded=(mode != "none"), answer_model=answer_model),
            attempts=attempts)
        row["answer_latency_ms"] = round((time.perf_counter() - started) * 1000)
        if not answer:
            raise ProviderReplyError("empty answer")
        row.update({"answer": answer, "answer_chars": len(answer), "answer_sha256": sha256_text(answer),
                    "answer_status": "ok"})
    except Exception as exc:
        row.update({"answer_status": "answer_error", "error_type": f"answer:{type(exc).__name__}"})
        return row
    try:
        started = time.perf_counter()
        score = call_with_retry(lambda: judge(q, item.get("gold_text") or "", answer, judge_model=judge_model),
                                attempts=attempts)
        row["judge_latency_ms"] = round((time.perf_counter() - started) * 1000)
        if 1 <= int(score) <= 5:
            row.update({"score": int(score), "judge_status": "ok"})
        else:
            row.update({"score": 0, "judge_status": "judge_error", "error_type": "judge:invalid_score"})
    except Exception as exc:
        row.update({"score": 0, "judge_status": "judge_error", "error_type": f"judge:{type(exc).__name__}"})
    return row


def _load_jsonl_latest(path):
    latest = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            for line in f:
                try:
                    row = json.loads(line)
                    latest[(str(row["id"]), str(row["mode"]), int(row["run"]))] = row
                except (ValueError, KeyError, TypeError):
                    continue  # 容忍中断留下的末尾半行
    return latest


def run_prepared_main(args, items, prepared_rows, modes):
    run_dir = args.run_dir
    os.makedirs(run_dir, exist_ok=True)
    checkpoint = args.checkpoint or os.path.join(run_dir, "primary.jsonl")
    out = args.out or os.path.join(run_dir, "primary.csv")
    if os.path.exists(checkpoint) and not args.resume:
        raise FileExistsError(f"检查点已存在，续跑请加 --resume: {checkpoint}")
    existing = _load_jsonl_latest(checkpoint)
    tasks = []
    for item in items:
        for mode in modes:
            for run in range(1, args.repeats + 1):
                key = (str(item["id"]), mode, run)
                old = existing.get(key)
                if (args.resume and old and old.get("answer_status") == "ok" and old.get("judge_status") == "ok"
                        and old.get("answer_model") == args.answer_model and old.get("judge_model") == args.judge_model):
                    continue
                tasks.append((item, mode, run))
    print(f"prepared={len(items)} tasks={len(tasks)} reused={len(items) * len(modes) * args.repeats - len(tasks)} workers={args.workers}", flush=True)
    lock = threading.Lock()
    done = 0
    if tasks:
        with open(checkpoint, "a", encoding="utf-8") as sink:
            with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
                futures = [pool.submit(run_prepared_one, item, mode, run, args.answer_model, args.judge_model, args.max_attempts)
                           for item, mode, run in tasks]
                for fut in concurrent.futures.as_completed(futures):
                    row = fut.result()
                    line = json.dumps(row, ensure_ascii=False) + "\n"
                    with lock:
                        sink.write(line)
                        sink.flush()
                        existing[(str(row["id"]), row["mode"], row["run"])] = row
                        done += 1
                        if done % 25 == 0 or done == len(tasks):
                            print(f"progress {done}/{len(tasks)}", flush=True)
    rows = sorted(existing.values(), key=lambda r: (str(r["id"]), r["mode"], int(r["run"])))
    tmp = out + ".tmp"
    os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
    with open(tmp, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=PREPARED_FIELDS, extrasaction="ignore")
        w.writeheader()
        w.writerows(rows)
    os.replace(tmp, out)
    for mode in modes:
        part = [r for r in rows if r["mode"] == mode]
        print(f"{mode}: rows={len(part)} answer_ok={sum(r['answer_status'] == 'ok' for r in part)} "
              f"judge_ok={sum(r['judge_status'] == 'ok' for r in part)} "
              f"avg={sum(r['score'] for r in part) / len(part):.3f}" if part else f"{mode}: rows=0")
    print(f"out={out} checkpoint={checkpoint}")
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8081")
    ap.add_argument("--token", default=os.environ.get("QQAI_TOKEN", ""))
    ap.add_argument("--file", default=os.path.join(REPO, "bench/rag/questions.jsonl"))
    ap.add_argument("--out", default=None)
    ap.add_argument("--prepared", default="", help="eval_prepare 冻结的 contexts.jsonl；提供时只从快照作答")
    ap.add_argument("--run-dir", default="", help="本阶段运行目录；默认保存 checkpoint 与 primary.csv")
    ap.add_argument("--checkpoint", default="", help="可选检查点 JSONL 路径")
    ap.add_argument("--resume", action="store_true", help="跳过已成功作答且成功评分的键，重试错误键")
    ap.add_argument("--max-attempts", type=int, default=3)
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--modes", default="none,full,rag")
    ap.add_argument("--repeats", type=int, default=1, help="同一题同一模式的独立作答/评分轮数")
    ap.add_argument("--answer-model", default=DEFAULT_MODEL, help="作答模型 provider/model")
    ap.add_argument("--judge-model", default=DEFAULT_MODEL,
                    help="裁判模型 provider/model；可靠性实验应指定与作答不同的模型")
    args = ap.parse_args()
    if not args.prepared and not os.environ.get("QQAI_SELF_QQ", "").strip():
        ap.error("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    if not args.prepared and not args.token:
        print("missing --token or QQAI_TOKEN", file=sys.stderr)
        return 2
    if args.repeats < 1:
        print("--repeats 必须 >= 1", file=sys.stderr)
        return 2
    try:
        parse_model_ref(args.answer_model)
        parse_model_ref(args.judge_model)
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 2
    with open(args.file, encoding="utf-8") as f:
        items = [json.loads(line) for line in f if line.strip()]
    if args.limit > 0:
        items = items[:args.limit]
    modes = [m.strip() for m in args.modes.split(",") if m.strip()]
    if args.prepared:
        if not args.run_dir:
            print("--prepared 需要 --run-dir", file=sys.stderr)
            return 2
        unsupported = [m for m in modes if m not in PREPARED_MODES]
        if unsupported:
            print(f"--prepared 不支持模式: {unsupported}", file=sys.stderr)
            return 2
        prepared = {}
        with open(args.prepared, encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    row = json.loads(line)
                    prepared[str(row["id"])] = row
        missing = [str(item["id"]) for item in items if str(item["id"]) not in prepared]
        if missing:
            print(f"快照缺少题目: {missing[:5]}", file=sys.stderr)
            return 2
        return run_prepared_main(args, [prepared[str(item["id"])] for item in items], prepared, modes)
    if not args.out:
        args.out = os.path.join(REPO, "bench/rag/results/answer-eval.csv")
    tasks = [(item, mode, run) for item in items for mode in modes for run in range(1, args.repeats + 1)]
    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        futs = [pool.submit(run_one, it, md, args.base, args.token, run,
                            args.answer_model, args.judge_model) for it, md, run in tasks]
        for fut in concurrent.futures.as_completed(futs):
            results.append(fut.result())
    results.sort(key=lambda r: (str(r["id"]), r["mode"], r["run"]))
    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["id", "type", "mode", "run", "score", "answer",
                                          "answer_model", "judge_model"])
        w.writeheader()
        w.writerows(results)
    for mode in modes:
        vals = [r["score"] for r in results if r["mode"] == mode]
        avg = sum(vals) / len(vals) if vals else 0
        good = sum(1 for v in vals if v >= 4) / len(vals) if vals else 0
        print(f"{mode}: observations={len(vals)} avg_score={avg:.2f} good_rate(>=4)={good:.3f} errors={sum(1 for v in vals if v == 0)}")
    print(f"answer_model={args.answer_model} judge_model={args.judge_model} repeats={args.repeats}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
