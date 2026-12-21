package com.qqai.kb;

/** 向量召回命中的消息切片。 */
public record KbVectorHit(long messageId, String chunkText, double score) {
}
