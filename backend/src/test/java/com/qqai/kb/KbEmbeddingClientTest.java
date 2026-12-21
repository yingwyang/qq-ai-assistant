package com.qqai.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbEmbeddingClientTest {

    @Test
    void warmupUsesEmbeddingEndpointAndAcceptsConfiguredDimension() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = ("{\"data\":[{\"index\":0,\"embedding\":[0.1,0.2]}],"
                    + "\"model\":\"test\",\"dim\":2}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            KbProperties properties = new KbProperties();
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            properties.getEmbedding().setDim(2);
            properties.getEmbedding().setWarmupTimeoutMs(10000);

            new KbEmbeddingClient(properties).warmup();

            JsonNode request = new ObjectMapper().readTree(requestBody.get());
            assertTrue(request.path("input").isArray());
            assertEquals("向量模型启动预热", request.path("input").get(0).asText());
        } finally {
            server.stop(0);
        }
    }
}
