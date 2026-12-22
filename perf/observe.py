"""Passive measurement of the existing snapshot scheduler. No SQL replay, no resets."""
import time
from common import Monitor, query, checksum, io, save, stats, REFRESH_DIGEST

digests = query("""SELECT DIGEST id, DIGEST_TEXT normalized
                   FROM performance_schema.events_statements_summary_by_digest
                   WHERE SCHEMA_NAME=DATABASE() AND """ + REFRESH_DIGEST + " ORDER BY LAST_SEEN DESC")
# A server may still have the previous scheduler SQL in its digest history after an upgrade.
digests = [next((r for r in digests if r["normalized"].startswith(kind)), None)
           for kind in ("UPDATE", "REPLACE")]
digests = [r for r in digests if r is not None]
kinds = {r["id"]: ("last" if r["normalized"].startswith("UPDATE") else "unread") for r in digests}
if len(kinds) != 2 or set(kinds.values()) != {"last", "unread"}:
    raise RuntimeError("expected exactly two scheduler digests")
save("sql-digests.json", digests)
ids = tuple(kinds)


def history():
    return query("""SELECT DIGEST id, TIMER_START t0,TIMER_END t1,TIMER_WAIT elapsed,
        ROWS_EXAMINED examined, ROWS_AFFECTED affected, ERRORS errors, WARNINGS warnings,
        LOCK_TIME lockPs, CREATED_TMP_DISK_TABLES diskTmp
        FROM performance_schema.events_statements_history
        WHERE CURRENT_SCHEMA=DATABASE() AND DIGEST IN (%s,%s) ORDER BY TIMER_START""", ids)


def state():
    values = query("""SELECT s.user_id,s.group_id,s.last_read_time,g.last_recv_ms,t.unread_count
        FROM group_read_state s LEFT JOIN chat_groups g ON g.group_id=s.group_id
        LEFT JOIN group_list_stats t ON s.user_id=t.user_id AND s.group_id=t.group_id
        ORDER BY s.user_id,s.group_id""")
    if not values or any(r["unread_count"] is None for r in values):
        raise RuntimeError("incomplete snapshot")
    return {"rows":len(values), "unread":sum(r["unread_count"] for r in values), "fingerprint":checksum(values)}


def counts():
    return {kinds[r["id"]]: r["n"] for r in query("""SELECT DIGEST id, COUNT_STAR n
        FROM performance_schema.events_statements_summary_by_digest
        WHERE SCHEMA_NAME=DATABASE() AND DIGEST IN (%s,%s)""", ids)}


last = max((r["t1"] for r in history()), default=0)
starts = []
raw = []
pending = None
for label, size in [("warmup",2), ("round1",5), ("round2",5), ("round3",5), ("round4",5)]:
    group = {"label":label, "before":state(), "ioBefore":io(), "countsBefore":counts(), "cycles":[]}
    raw.append(group)
    with Monitor() as mon:
        deadline = time.monotonic() + 100
        while len(group["cycles"]) < size:
            time.sleep(0.25)
            if time.monotonic() > deadline:
                raise RuntimeError("no complete cycles within 100s")
            for r in history():
                if r["t1"] <= last:
                    continue
                last = r["t1"]
                k = kinds[r.pop("id")]
                if k == "last":
                    pending = r
                elif pending:
                    cycle = {"last":pending,"unread":r,
                             "pairMs":(r["t1"]-pending["t0"])/1e9,
                             "gapMs":(r["t0"]-pending["t1"])/1e9,
                             "intervalMs":(pending["t0"]-starts[-1])/1e9 if starts else None}
                    starts.append(pending["t0"])
                    group["cycles"].append(cycle)
                    pending = None
                    save("cycles.json", raw)
    group.update(mon.cost, after=state(), ioAfter=io(), countsAfter=counts())
    group["meanMs"] = sum(x["pairMs"] for x in group["cycles"]) / size
    group["consistent"] = (group["before"] == group["after"] and
        all(group["ioBefore"][k][1] == group["ioAfter"][k][1] for k in ("messages", "group_read_state"))
        and all(group["countsAfter"][k] - group["countsBefore"][k] == size for k in ("last","unread"))
        and not any(x[k]["errors"] or x[k]["warnings"] for x in group["cycles"] for k in ("last","unread")))
    save("cycles.json", raw)
    print(label, round(group["meanMs"],2), group["consistent"],flush=True)
if not all(x["consistent"] for x in raw[1:]):
    raise RuntimeError("changing data, missing samples, SQL warning or failure; inspect cycles.json")
print(stats([r["meanMs"] for r in raw[1:]]))
