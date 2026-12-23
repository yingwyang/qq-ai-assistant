"""Real-time benchmark scope shared by retrieval, reference text and the full-day baseline."""
import os


def account():
    value = os.environ.get("QQAI_SELF_QQ", "").strip()
    if not value:
        raise ValueError("实时评测须设置 QQAI_SELF_QQ（接收账号或 official）")
    return value


def visible_messages(group_id):
    # The legacy MySQL CLI accepts SQL text only. Keep identifiers as UTF-8 data.
    def literal(value):
        return "_utf8mb4 X'" + str(value).encode("utf-8").hex() + "'"

    return (f"group_id={literal(group_id)} AND self_qq={literal(account())} "
            "AND deleted=0 AND recalled=0 AND archived=0")
