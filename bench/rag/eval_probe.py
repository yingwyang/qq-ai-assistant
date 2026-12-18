#!/usr/bin/env python3
"""在正式评分前验证模型真的按要求作答，而不只是返回非空文本。"""
import argparse
import datetime
import json
import os
import sys
import time

import eval_answer

PROMPT = "Reply with exactly OK and nothing else."


def probe_model(model_ref):
    started = time.perf_counter()
    result = {"model": model_ref, "prompt": PROMPT, "pass": False, "status": ""}
    try:
        text = eval_answer.astrbot_chat(PROMPT, timeout=45, model_ref=model_ref)
        result.update({"latencyMs": round((time.perf_counter() - started) * 1000),
                       "responseLength": len(text), "responseSha256": eval_answer.sha256_text(text)})
        if text.strip(" .`\n\r\t").lower() == "ok":
            result.update({"pass": True, "status": "ok"})
        elif eval_answer.is_provider_failure(text):
            result.update({"pass": False, "status": "provider_failure_text"})
        else:
            result.update({"pass": False, "status": "unexpected_nonempty_text"})
    except Exception as exc:
        result.update({"latencyMs": round((time.perf_counter() - started) * 1000),
                       "pass": False, "status": "transport_error", "errorType": type(exc).__name__})
    return result


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--models", nargs="+", default=[eval_answer.DEFAULT_MODEL, eval_answer.DEFAULT_JUDGE, "opencodego/claude-haiku-5-5"])
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    result = {"schema": "qqai.rag.model-probe.v1", "createdAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "routing": "selected_provider=full provider instance id; selected_model=model name", "models": []}
    for model in args.models:
        item = probe_model(model)
        result["models"].append(item)
        print(f"{model}: {item['status']} pass={item['pass']} ms={item['latencyMs']}")
    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
        f.write("\n")
    return 0 if all(item["pass"] for item in result["models"]) else 1


if __name__ == "__main__":
    sys.exit(main())
