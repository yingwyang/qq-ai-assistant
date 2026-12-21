package com.qqai.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Embedding sidecar 的组件描述符回归：防止配置被误写到 dev profile 文档或漏掉关键字段，
 * 导致管理后台看不到组件、启动后探活失败或停止时误杀无关进程。
 */
class ComponentEmbeddingDescriptorTest {

    private static final Path MAIN_YML = Path.of("src", "main", "resources", "application.yml");

    @Test
    @DisplayName("默认文档注册 embedding sidecar：Supervised、Python 入口、HTTP 探活与进程树停止")
    @SuppressWarnings("unchecked")
    void embeddingDescriptorRegisteredInDefaultProfile() throws IOException {
        String yml = Files.readString(MAIN_YML);
        String defaultDoc = yml.split("(?m)^---\\s*$", 2)[0];
        Map<String, Object> root = new Yaml().load(defaultDoc);
        Map<String, Object> component = (Map<String, Object>) root.get("component");
        assertNotNull(component, "component: 配置应位于默认 YAML 文档（第一个 --- 之前）");
        List<Map<String, Object>> components = (List<Map<String, Object>>) component.get("components");

        Map<String, Object> embedding = components.stream()
                .filter(item -> "embedding".equals(item.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("component.components 缺少 id: embedding"));

        assertEquals("embedding", embedding.get("legacy-key"));
        assertEquals("Embedding（RAG）", embedding.get("display-name"));
        assertEquals("rag", embedding.get("capability"));
        assertEquals("SUPERVISED", embedding.get("launch-mode"));
        assertEquals(List.of("${EMBEDDING_PYTHON:python}", "server.py"), embedding.get("command"));
        assertEquals("${EMBEDDING_HOME:../embedding}", embedding.get("workdir"));
        assertEquals(List.of(8099), embedding.get("ports"));
        assertEquals(120000, ((Number) embedding.get("startup-timeout-ms")).intValue());
        assertEquals("PROCESS_TREE", embedding.get("stop-strategy"));
        assertEquals(Boolean.TRUE, embedding.get("adopt-external"));
        assertEquals("${EMBEDDING_AUTO_START:true}", embedding.get("auto-start"));
        assertEquals("${EMBEDDING_START_ON_BOOT:true}", embedding.get("start-on-boot"));
        assertEquals(40, ((Number) embedding.get("order")).intValue());
        assertFalse(embedding.containsKey("web-ui"), "sidecar 没有 WebUI，不应让前端渲染死链");

        Map<String, Object> probe = (Map<String, Object>) embedding.get("probe");
        assertNotNull(probe);
        assertEquals("http", probe.get("type"));
        assertEquals(8099, ((Number) probe.get("port")).intValue());
        assertEquals("/health", probe.get("path"));
        assertEquals(2000, ((Number) probe.get("timeout-ms")).intValue());

        long distinctIds = components.stream().map(item -> item.get("id")).distinct().count();
        assertEquals(components.size(), distinctIds, "组件 id 必须唯一");
        assertTrue(components.stream().anyMatch(item -> "gpt-sovits".equals(item.get("id"))),
                "既有组件不能被误删");
    }
}
