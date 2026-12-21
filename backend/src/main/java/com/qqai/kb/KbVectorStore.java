package com.qqai.kb;

import java.util.List;

/** 可替换的向量召回后端。实现必须自行完成群和接收账号隔离。 */
public interface KbVectorStore {

    String name();

    List<KbVectorHit> search(String groupId, String selfQq, float[] queryVector, int limit, double minScore);
}
