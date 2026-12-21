package com.qqai.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.Message;
import com.qqai.entity.MessageEmbedding;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QdrantKbVectorStoreTest {

    @Test
    void sendsFilteredQueryAndParsesPayload() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> apiKey = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/collections/qqai_messages_current/points/query", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            apiKey.set(exchange.getRequestHeaders().getFirst("api-key"));
            byte[] response = """
                    {"result":{"points":[{"id":"p-1","score":0.88,"payload":{"message_db_id":42,"chunk_text":"hello"}}]},"status":"ok","time":0.001}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            KbProperties properties = new KbProperties();
            properties.getQdrant().setEnabled(true);
            properties.getQdrant().setUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getQdrant().setApiKey("test-key");
            properties.getQdrant().setModelVersion("model-v1");
            QdrantKbVectorStore store = new QdrantKbVectorStore(properties);

            List<KbVectorHit> hits = store.search("g-1", "qq-1", new float[]{0.1f, 0.2f}, 5, 0.3);

            assertEquals(1, hits.size());
            assertEquals(42L, hits.get(0).messageId());
            assertEquals("hello", hits.get(0).chunkText());
            assertEquals(0.88, hits.get(0).score(), 0.0001);
            assertEquals("test-key", apiKey.get());
            JsonNode request = new ObjectMapper().readTree(body.get());
            assertEquals(5, request.path("limit").asInt());
            assertEquals(0.3, request.path("score_threshold").asDouble(), 0.0001);
            assertEquals("g-1", request.at("/filter/must/0/match/value").asText());
            assertEquals("qq-1", request.at("/filter/must/1/match/value").asText());
            assertEquals("model-v1", request.at("/filter/must/2/match/value").asText());
            assertTrue(request.path("query").isArray());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void writesDeterministicPointAndDeletesByMessage() throws Exception {
        AtomicReference<String> upsertBody = new AtomicReference<>();
        AtomicReference<String> deleteBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/collections/qqai_messages_current/points", exchange -> {
            if ("PUT".equals(exchange.getRequestMethod())) {
                upsertBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            byte[] response = "{\"result\":{\"operation_id\":1,\"status\":\"completed\"},\"status\":\"ok\",\"time\":0.001}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.createContext("/collections/qqai_messages_current/points/delete", exchange -> {
            deleteBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"result\":{\"operation_id\":2,\"status\":\"completed\"},\"status\":\"ok\",\"time\":0.001}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            KbProperties properties = new KbProperties();
            properties.getQdrant().setEnabled(true);
            properties.getQdrant().setUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getQdrant().setApiKey("test-key");
            properties.getQdrant().setModelVersion("model-v1");
            QdrantKbVectorStore store = new QdrantKbVectorStore(properties);
            Message message = new Message();
            message.setId(42L);
            message.setMessageId("platform-42");
            message.setGroupId("g-1");
            message.setSelfQq("qq-1");
            message.setContent("hello");
            message.setSendTime(java.time.LocalDateTime.of(2026, 12, 21, 12, 0));
            MessageEmbedding row = new MessageEmbedding();
            row.setId(99L);
            row.setMessageId(42L);
            row.setGroupId("g-1");
            row.setChunkIndex(0);
            row.setChunkText("hello chunk");
            row.setVector("[0.1,0.2]");
            row.setModel("BAAI/bge-small-zh-v1.5");
            row.setDim(2);
            row.setContentHash("hash");

            store.upsertMessage(message, List.of(row));
            store.deleteByMessageId(42L);

            JsonNode upsert = new ObjectMapper().readTree(upsertBody.get());
            assertEquals(QdrantPointIds.forChunk(42L, 0), upsert.at("/points/0/id").asText());
            assertEquals(99L, upsert.at("/points/0/payload/embedding_id").asLong());
            assertEquals("model-v1", upsert.at("/points/0/payload/model_version").asText());
            JsonNode delete = new ObjectMapper().readTree(deleteBody.get());
            assertEquals("message_db_id", delete.at("/filter/must/0/key").asText());
            assertEquals(42L, delete.at("/filter/must/0/match/value").asLong());
        } finally {
            server.stop(0);
        }
    }
}
