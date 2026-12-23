package com.qqai.kb;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbControllerNeighborhoodTest {

    @Test
    void evidenceChecksPermissionBeforeLookupAndReturnsOnlyOriginalTextAndAttribution() {
        KbSearchService search = mock(KbSearchService.class);
        SecurityHelper security = mock(SecurityHelper.class);
        KbController controller = new KbController(search, mock(KbIndexService.class),
                mock(KbVectorHealthService.class), new KbProperties(), security);
        when(security.getCurrentUserId()).thenReturn(2L);
        assertEquals(400, controller.evidence("g1", "", 10L).getStatusCode().value());
        assertEquals(403, controller.evidence("g1", "10001", 10L).getStatusCode().value());
        verify(search, never()).evidence("g1", "10001", 10L);
        when(security.hasAccountAccess("g1", "10001")).thenReturn(true);
        assertEquals(404, controller.evidence("g1", "10001", 10L).getStatusCode().value());
        when(search.evidence("g1", "10001", 10L)).thenReturn(java.util.Optional.of(
                new KbSnippet(10L, LocalDateTime.now(), "甲", "原文", 0)));
        var response = controller.evidence("g1", "10001", 10L);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals(java.util.Set.of("messageId", "sendTime", "sender", "content"), response.getBody().getData().keySet());
    }

    @SuppressWarnings("unchecked")
    @Test
    void neighborsParamAddsNestedContextWithoutChangingTopLevelAnchors() {
        KbSearchService search = mock(KbSearchService.class);
        SecurityHelper security = mock(SecurityHelper.class);
        when(security.getCurrentUserId()).thenReturn(2L);
        when(security.isAdmin()).thenReturn(true);
        when(security.hasAccountAccess("g1", "2488130337")).thenReturn(true);
        LocalDateTime time = LocalDateTime.of(2026, 12, 17, 20, 0);
        KbSnippet anchor = new KbSnippet(10L, time, "甲(QQ 1)", "锚点", 0.7, List.of(
                new KbNeighbor(9L, time.minusMinutes(1), "乙", "前文", -1)));
        KbSnippet isolated = new KbSnippet(20L, time, "丙", "无邻域锚点", 0.5);
        when(search.searchWithNeighbors("g1", "2488130337", "问题", 5)).thenReturn(List.of(anchor, isolated));
        KbController controller = new KbController(search, mock(KbIndexService.class),
                mock(KbVectorHealthService.class), new KbProperties(), security);

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> response = controller.search("问题", "g1", "2488130337", 5, true);

        assertEquals(200, response.getStatusCode().value());
        List<Map<String, Object>> data = response.getBody().getData();
        assertEquals(2, data.size(), "邻域嵌套在锚点中，不改变 Top-K 行数与锚点排名");
        assertEquals(10L, data.get(0).get("messageId"));
        List<Map<String, Object>> neighbors = (List<Map<String, Object>>) data.get(0).get("neighbors");
        assertNotNull(neighbors);
        assertEquals(1, neighbors.size());
        assertEquals(9L, neighbors.get(0).get("messageId"));
        assertEquals(-1, neighbors.get(0).get("offset"));
        assertEquals("前文", neighbors.get(0).get("content"));
        assertEquals(List.of(), data.get(1).get("neighbors"),
                "显式 neighbors=true 时无邻域的锚点也返回空数组，响应形状稳定");
        verify(search).searchWithNeighbors("g1", "2488130337", "问题", 5);
    }

    @Test
    void defaultRequestKeepsRawSearchContractForBenchmarkAndCallers() {
        KbSearchService search = mock(KbSearchService.class);
        SecurityHelper security = mock(SecurityHelper.class);
        when(security.getCurrentUserId()).thenReturn(2L);
        when(security.isAdmin()).thenReturn(true);
        when(security.hasAccountAccess("g1", "2488130337")).thenReturn(true);
        KbSnippet raw = new KbSnippet(10L, LocalDateTime.now(), "甲", "锚点", 0.7);
        when(search.search("g1", "2488130337", "问题", 5)).thenReturn(List.of(raw));
        KbController controller = new KbController(search, mock(KbIndexService.class),
                mock(KbVectorHealthService.class), new KbProperties(), security);

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> response = controller.search("问题", "g1", "2488130337", 5, false);

        assertEquals(200, response.getStatusCode().value());
        assertFalse(response.getBody().getData().get(0).containsKey("neighbors"),
                "未显式开启时不增加响应字段，原检索评测只读取锚点");
        verify(search, never()).searchWithNeighbors("g1", "2488130337", "问题", 5);
        assertTrue(raw.neighbors().isEmpty());
    }

    @Test
    void missingOrForeignScopeIsRejectedBeforeRetrieval() {
        KbSearchService search = mock(KbSearchService.class);
        SecurityHelper security = mock(SecurityHelper.class);
        when(security.getCurrentUserId()).thenReturn(2L);
        when(security.hasAccountAccess("g1", "2488130337")).thenReturn(false);
        KbController controller = new KbController(search, mock(KbIndexService.class),
                mock(KbVectorHealthService.class), new KbProperties(), security);

        assertEquals(400, controller.search("问题", "g1", null, 5, true).getStatusCode().value());
        assertEquals(403, controller.search("问题", "g1", "2488130337", 5, true).getStatusCode().value());
        verify(search, never()).searchWithNeighbors(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt());
        verify(search, never()).search(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt());
    }
}
