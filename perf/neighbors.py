"""Replay only the SQL fetch stage, with anonymized output, never the LLM or live user API."""
import time
import statistics
from common import cfg, Monitor, query, save, checksum, io, stats, traffic, after_refresh

for name in ("KB_NEIGHBOR_BEFORE", "KB_NEIGHBOR_AFTER"):
    if int(cfg.get(name,"2")) != 2:
        raise RuntimeError("expected default two neighbors on each side")
if cfg.get("KB_NEIGHBOR_EXPANSION_ENABLED","true").lower() != "true":
    raise RuntimeError("neighbor expansion disabled")

# Five positions from each of 20 strata in the largest active group/account scope.
# IDs/timestamps used privately to bind parameters are not written to disk.
initial = io()
group = query("""SELECT group_id, self_qq, COUNT(*) AS n FROM messages
    WHERE deleted=0 AND archived=0 AND recalled=0 AND self_qq IS NOT NULL AND self_qq<>''
    GROUP BY group_id, self_qq ORDER BY n DESC, group_id, self_qq LIMIT 1""")[0]
scope = (group["group_id"],group["self_qq"])
choices = query("""SELECT m.id,m.send_time FROM messages m
    WHERE m.group_id=%s AND m.self_qq=%s AND m.deleted=0 AND m.archived=0 AND m.recalled=0
    AND m.send_time IS NOT NULL AND EXISTS(SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)
    ORDER BY m.send_time,m.id""", scope)
if len(choices) < 100:
    raise RuntimeError("need at least 100 indexed messages")
items = [choices[(2*i+1)*len(choices)//200] for i in range(100)]
# Interleave distant anchors within a single request.
batches = [[items[i+20*j] for j in range(5)] for i in range(20)]
conditions = """SELECT m.* FROM messages m WHERE m.group_id=%s AND m.self_qq=%s
    AND m.deleted=0 AND m.recalled=0 AND m.archived=0 AND m.send_time IS NOT NULL
    AND (m.send_time {op} %s OR (m.send_time=%s AND m.id {op} %s))
    ORDER BY m.send_time {order},m.id {order} LIMIT 6"""
statements = {key:conditions.format(op=op,order=order) for key,op,order in
              (("prev","<","DESC"),("next",">","ASC"))}
data = dict(eligible=group["n"], indexed=len(choices), inputHash=checksum(items),
            queries=statements, ioBefore=initial, runs=[])
reference = {}


def run(k, idx, audit=False):
    measurements, signatures, fetched, consumed, content, surplus = [], [], 0, 0, 0, 0
    with Monitor() as clock:
        for anchors in batches:
            responses = []
            t0 = time.perf_counter_ns()
            for a in anchors[:k]:
                args = scope + (a["send_time"], a["send_time"], a["id"])
                for direction,sql in statements.items():
                    rows = query(sql, args)
                    responses.append((a, direction, rows))
            measurements.append((time.perf_counter_ns() - t0)/1e6)
            # Check scope and directional ordering after each timed block.
            for a, direction, rows in responses:
                order = [(r["send_time"],r["id"]) for r in rows]
                assert order == sorted(order, reverse=direction=="prev")
                assert len(set(order)) == len(order) <= 6
                for t, rid in order:
                    assert rid != a["id"] and ((t,rid)<(a["send_time"],a["id"])) == (direction=="prev")
                assert all((r["group_id"],r["self_qq"]) == scope and
                           all(r[f] in (0, b"\x00") for f in ("archived","recalled","deleted")) for r in rows)
                signatures.append([(r["id"],r["send_time"],r["content"]) for r in rows[:2]])
                fetched += len(rows)
                consumed += min(2,len(rows))
                if audit:
                    sizes = [len((r["content"] or "").encode("utf-8")) for r in rows]
                    content += sum(sizes)
                    surplus += sum(sizes[2:])
    label = checksum(signatures)
    if reference.setdefault(k, label) != label:
        raise RuntimeError("candidate identities or text changed")
    report = dict(**clock.cost, k=k, round=idx, audit=audit, queries=2*k*len(batches),
                  fetched=fetched, considered=consumed, candidateHash=label, requestMs=measurements,
                  meanMs=statistics.mean(measurements), p95Ms=sorted(measurements)[18])
    if audit:
        report.update(contentBytes=content, unreadContentBytes=surplus)
    return report


for i in range(-2, 6):
    signals = after_refresh() if i > 0 or i == -2 else traffic()
    for k in ((5,3) if i%2==0 else (3,5)):
        sample = run(k,i)
        sample.update(trafficBefore=signals, trafficAfter=traffic())
        data["runs"].append(sample)
    save("neighbors.json",data)
    time.sleep(0.25)
data["audit"] = [run(k,0,True) for k in (3,5)]
data["ioAfter"]=io()
data["stableInputs"]=initial["messages"][1]==data["ioAfter"]["messages"][1]
save("neighbors.json",data)
if not data["stableInputs"]:
    raise RuntimeError("message changes detected")
for k in (3,5):
    print("K",k,stats([r["meanMs"] for r in data["runs"] if r["round"]>0 and r["k"]==k]))
