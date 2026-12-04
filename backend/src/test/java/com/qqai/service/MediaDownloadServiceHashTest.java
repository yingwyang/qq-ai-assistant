package com.qqai.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MediaDownloadServiceHashTest {

    @Test
    void sha256MatchesKnownDigest() throws Exception {
        Path tmp = Files.createTempFile("qqai-hash-", ".txt");
        try {
            Files.writeString(tmp, "abc");
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                    MediaDownloadService.sha256Hex(tmp));
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
