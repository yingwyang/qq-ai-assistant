#!/usr/bin/env python3
"""冻结 RAG 评测输入：每题抓一次检索响应，派生只锚点与锚点+邻域两种上下文。

原始快照含真实群聊，只写本地运行目录（bench/rag/runs 已忽略），不入库。
"""
import argparse
import datetime
import hashlib
import json
import os
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

import eval_scope

import eval_answer

SCHEMA = "qqai.rag.prepared.v1"


def file_sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def format_contexts(hits):
    """从同一命中数组生成 A/B 两种编号上下文，唯一差异是追加去重邻域。"""
    anchor_ids, anchors = [], []
    seen = set()
    for h in hits:
        mid = h.get("messageId")
        if mid in seen:
            continue
        seen.add(mid)
        anchor_ids.append(mid)
        anchors.append((mid, h.get("sender") or "", h.get("content") or ""))
    plain = "\n".join(f"[{i + 1}] {sender}: {text}" for i, (_, sender, text) in enumerate(anchors))
    with_ids = list(anchors)
    for h in hits:
        for n in h.get("neighbors") or []:
            mid = n.get("messageId")
            if mid in seen:
                continue
            seen.add(mid)
            with_ids.append((mid, n.get("sender") or "", n.get("content") or ""))
    expanded = "\n".join(f"[{i + 1}] {sender}: {text}" for i, (_, sender, text) in enumerate(with_ids))
    return {
        "rag_plain": plain, "rag": expanded,
        "anchor_ids": anchor_ids, "expanded_ids": [x[0] for x in with_ids],
    }


def search(base, token, group_id, question, topk):
    qs = urllib.parse.urlencode({"q": question, "groupId": group_id, "selfQq": eval_scope.account(), "topK": topk, "neighbors": "true"})
    req = urllib.request.Request(f"{base}/api/kb/search?{qs}")
    req.add_header("Cookie", f"qqai_token={token}")
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8")).get("data") or []


def prepare(items, search_fn, gold_fn, full_fn, topk=5):
    rows = []
    for item in items:
        gid, question, gold_ids = item["group_id"], item["question"], item.get("gold_message_ids") or []
        hits = search_fn(gid, question, topk)
        if not isinstance(hits, list) or len(hits) > topk:
            raise ValueError(f"{item.get('id')}: 检索返回不是最多 {topk} 条的锚点数组")
        contexts = format_contexts(hits)
        full = full_fn(gid, gold_ids)
        row = {
            "schema": SCHEMA, "id": item["id"], "type": item.get("type") or "",
            "group_id": gid, "question": question, "gold_message_ids": [int(x) for x in gold_ids],
            "gold_text": gold_fn(gid, gold_ids),
            "contexts": {"full": full or "（当天没有可用群记录）", "rag_plain": contexts["rag_plain"], "rag": contexts["rag"]},
            "evidence": {"anchor_ids": contexts["anchor_ids"], "expanded_ids": contexts["expanded_ids"],
                         "anchor_count": len(contexts["anchor_ids"]), "expanded_count": len(contexts["expanded_ids"])},
        }
        for key, text in row["contexts"].items():
            row[f"{key}_sha256"] = eval_answer.sha256_text(text)
        rows.append(row)
    return rows


def scalar(sql):
    value = eval_answer.mysql(sql).strip()
    return int(value) if value.lstrip("-").isdigit() else value


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--base", default="http://127.0.0.1:8081")
    ap.add_argument("--token", default=os.environ.get("QQAI_TOKEN", ""))
    ap.add_argument("--file", default=os.path.join(eval_answer.REPO, "bench/rag/questions.jsonl"))
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--topk", type=int, default=5)
    ap.add_argument("--answer-model", default=eval_answer.DEFAULT_MODEL)
    ap.add_argument("--judge-model", default=eval_answer.DEFAULT_JUDGE)
    args = ap.parse_args()
    if not os.environ.get("QQAI_SELF_QQ", "").strip():
        ap.error("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    if not args.token:
        print("missing --token or QQAI_TOKEN", file=sys.stderr)
        return 2
    with open(args.file, encoding="utf-8") as f:
        items = [json.loads(line) for line in f if line.strip()]
    if len(items) != 100 or len({str(x["id"]) for x in items}) != len(items):
        print("需要100道不重复的题", file=sys.stderr)
        return 2
    groups = {str(item["group_id"]) for item in items}
    if len(groups) != 1:
        ap.error("每份快照只评测一个群和一个接收账号")
    visible = eval_scope.visible_messages(groups.pop())
    out_dir = os.path.abspath(args.out_dir)
    os.makedirs(out_dir, exist_ok=True)
    contexts_path = os.path.join(out_dir, "contexts.jsonl")
    if os.path.exists(contexts_path):
        print(f"快照已存在，不覆盖: {contexts_path}", file=sys.stderr)
        return 2
    try:
        rows = prepare(items, lambda gid, q, k: search(args.base, args.token, gid, q, k),
                        eval_answer.gold_text, eval_answer.full_context, args.topk)
    except (OSError, ValueError, KeyError, urllib.error.URLError) as exc:
        print(f"eval_prepare: {exc}", file=sys.stderr)
        return 2
    tmp = contexts_path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        for row in rows:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")
    os.replace(tmp, contexts_path)
    git_commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=eval_answer.REPO, capture_output=True, text=True).stdout.strip()
    manifest = {
        "schema": SCHEMA, "createdAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "gitCommit": git_commit, "selfQq": eval_scope.account(), "questions": len(rows), "topK": args.topk,
        "answerModel": args.answer_model, "judgeModel": args.judge_model,
        "questionIds": [r["id"] for r in rows],
        "questionsSha256": file_sha256(args.file),
        "contextsSha256": file_sha256(contexts_path),
        "evalAnswerSourceSha256": file_sha256(eval_answer.__file__),
        "promptContract": "eval_answer.ask_with_context + judge; existing prompts unchanged",
        "goldCount": sum(len(r["gold_message_ids"]) for r in rows),
        "ragEmpty": sum(1 for r in rows if not r["contexts"]["rag"].strip()),
        "neighborsAddedTotal": sum(r["evidence"]["expanded_count"] - r["evidence"]["anchor_count"] for r in rows),
        "db": {
            "messagesInEvalGroup": scalar(f"SELECT COUNT(*) FROM messages WHERE {visible}"),
            "embeddingRowsInEvalGroup": scalar(f"SELECT COUNT(*) FROM message_embedding WHERE message_id IN (SELECT id FROM messages WHERE {visible})"),
            "embeddingRowsAllGroups": scalar("SELECT COUNT(*) FROM message_embedding"),
        },
    }
    manifest_path = os.path.join(out_dir, "manifest.json")
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps({k: manifest[k] for k in ("questions", "topK", "contextsSha256", "ragEmpty", "neighborsAddedTotal", "db")}, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
