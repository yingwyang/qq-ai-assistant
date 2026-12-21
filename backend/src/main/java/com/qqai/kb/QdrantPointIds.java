package com.qqai.kb;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/** 与导入脚本一致的 UUIDv5，一条消息切片对应稳定 Point ID。 */
public final class QdrantPointIds {

    private static final UUID URL_NAMESPACE = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8");

    private QdrantPointIds() {
    }

    public static String forChunk(long messageId, int chunkIndex) {
        String name = "qqai:message:" + messageId + ":chunk:" + chunkIndex;
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            ByteBuffer namespace = ByteBuffer.allocate(16);
            namespace.putLong(URL_NAMESPACE.getMostSignificantBits());
            namespace.putLong(URL_NAMESPACE.getLeastSignificantBits());
            sha1.update(namespace.array());
            byte[] hash = sha1.digest(name.getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            ByteBuffer bytes = ByteBuffer.wrap(hash);
            return new UUID(bytes.getLong(), bytes.getLong()).toString();
        } catch (Exception e) {
            throw new IllegalStateException("生成 Qdrant Point ID 失败", e);
        }
    }
}
