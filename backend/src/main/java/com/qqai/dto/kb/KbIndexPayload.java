package com.qqai.dto.kb;

/** 群消息索引任务载荷：只带消息主键，消费时再取最新状态。 */
public class KbIndexPayload {
    private Long messageId;

    public KbIndexPayload() {
    }

    public KbIndexPayload(Long messageId) {
        this.messageId = messageId;
    }

    public Long getMessageId() { return messageId; }
    public void setMessageId(Long messageId) { this.messageId = messageId; }

    @Override
    public String toString() {
        return "KbIndexPayload{messageId=" + messageId + '}';
    }
}
