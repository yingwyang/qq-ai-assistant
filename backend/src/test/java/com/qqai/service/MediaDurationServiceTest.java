package com.qqai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 媒体时长探测：解析、路径防护、ffprobe 定位。真实探测依赖本机 ffprobe，单测不覆盖进程调用。 */
class MediaDurationServiceTest {

    @Test
    void parseDurationRoundsSeconds() {
        assertEquals(12, MediaDurationService.parseDurationOutput("12.34\n"));
        assertEquals(63, MediaDurationService.parseDurationOutput(" 62.6 "));
        assertEquals(1, MediaDurationService.parseDurationOutput("0.4"));
    }

    @Test
    void parseDurationRejectsUnusableValues() {
        assertNull(MediaDurationService.parseDurationOutput(null));
        assertNull(MediaDurationService.parseDurationOutput(""));
        assertNull(MediaDurationService.parseDurationOutput("N/A"));
        assertNull(MediaDurationService.parseDurationOutput("0"));
        assertNull(MediaDurationService.parseDurationOutput("-3.2"));
        assertNull(MediaDurationService.parseDurationOutput("not-a-number"));
        assertNull(MediaDurationService.parseDurationOutput("999999"), "超过 24 小时按解析异常处理");
    }

    @Test
    void resolveLocalFileMapsImagesPrefix(@TempDir Path root) throws IOException {
        Path voiceDir = Files.createDirectories(root.resolve("voice/123/2026-12-06"));
        Path file = voiceDir.resolve("a.mp3");
        Files.writeString(file, "fake");

        MediaDurationService service = new MediaDurationService();
        ReflectionTestUtils.setField(service, "mediaRoot", root.toString());

        assertEquals(file.toAbsolutePath().normalize(),
                service.resolveLocalFile("/images/voice/123/2026-12-06/a.mp3"));
        assertNull(service.resolveLocalFile("/images/voice/123/missing.mp3"));
        assertNull(service.resolveLocalFile("https://example.com/a.mp3"));
        assertNull(service.resolveLocalFile("[语音已过期]"));
        assertNull(service.resolveLocalFile("/uploads/a.mp3"));
    }

    @Test
    void resolveLocalFileBlocksTraversal(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("secret.mp3"), "secret");
        Path images = Files.createDirectories(root.resolve("images"));
        MediaDurationService service = new MediaDurationService();
        ReflectionTestUtils.setField(service, "mediaRoot", images.toString());

        assertNull(service.resolveLocalFile("/images/../secret.mp3"));
    }

    @Test
    void probeReturnsNullForMissingFile(@TempDir Path root) {
        MediaDurationService service = new MediaDurationService();
        assertNull(service.probe(root.resolve("nope.mp4")));
        assertNull(service.probe(null));
    }

    @Test
    void probeCommandPrefersSiblingFfprobe(@TempDir Path bin) throws IOException {
        Path ffmpeg = Files.createFile(bin.resolve("ffmpeg.exe"));
        Path ffprobe = Files.createFile(bin.resolve("ffprobe.exe"));

        MediaDurationService service = new MediaDurationService();
        ReflectionTestUtils.setField(service, "ffmpegPath", ffmpeg.toString());
        ReflectionTestUtils.setField(service, "probePathConfig", "");
        assertEquals(ffprobe.toAbsolutePath().toString(), service.resolveProbeCommand());

        // 没有同目录 ffprobe 时退回 PATH
        Files.delete(ffprobe);
        assertEquals("ffprobe", service.resolveProbeCommand());
    }

    @Test
    void probeCommandHonoursExplicitConfig(@TempDir Path bin) {
        MediaDurationService service = new MediaDurationService();
        ReflectionTestUtils.setField(service, "ffmpegPath", "D:/x/ffmpeg.exe");
        ReflectionTestUtils.setField(service, "probePathConfig", " D:/tools/ffprobe.exe ");
        assertEquals("D:/tools/ffprobe.exe", service.resolveProbeCommand());
    }
}
