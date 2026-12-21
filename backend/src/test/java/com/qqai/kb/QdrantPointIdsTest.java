package com.qqai.kb;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QdrantPointIdsTest {

    @Test
    void matchesPythonUuid5NamespaceUrl() {
        assertEquals("3798b79d-6c77-5c3c-b3c7-5583d624c491", QdrantPointIds.forChunk(42L, 0));
        assertEquals("0b56cf98-7786-5968-b864-f02a2bf5e27b", QdrantPointIds.forChunk(61331L, 0));
    }
}
