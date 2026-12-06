package com.qqai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/**
 * 音视频时长探测。
 *
 * <p>OneBot 的语音/视频消息段只带 file/url，不带时长；前端若等媒体元数据加载完再显示，
 * 未点播时就只能显示 0。因此服务端在媒体落盘后用 ffprobe 读一次时长，写进
 * {@code messages.media_duration}，前端点播前即可显示「12"」「01:03」。</p>
 *
 * <p>探测失败（ffprobe 缺失、文件损坏、腾讯缩略图伪装成视频）一律返回 null，不抛异常：
 * 时长只是展示信息，不能阻塞消息入库。</p>
 */
@Service
public class MediaDurationService {

    private static final Logger log = LoggerFactory.getLogger(MediaDurationService.class);

    /** 探测进程超时；正常本地文件 50ms 内返回，5s 足够兜住磁盘卡顿 */
    private static final long PROBE_TIMEOUT_MS = 5000L;

    /** 合理上限：24 小时，超过视为解析异常（例如把字节数当秒数） */
    private static final int MAX_DURATION_SECONDS = 24 * 3600;

    @Value("${file.storage.local-path:./uploads/images}")
    private String mediaRoot;

    @Value("${ffmpeg.path:ffmpeg}")
    private String ffmpegPath;

    /** 显式指定 ffprobe 路径；留空时按 ffmpeg 路径推导同目录 ffprobe，再退回 PATH */
    @Value("${ffmpeg.probe-path:}")
    private String probePathConfig;

    /**
     * 按消息内容（形如 {@code /images/voice/<group>/<date>/x.mp3}）探测时长。
     *
     * @return 秒数；非本地媒体、文件不存在或探测失败返回 null
     */
    public Integer probeByContent(String content) {
        Path file = resolveLocalFile(content);
        if (file == null) {
            return null;
        }
        return probe(file);
    }

    /**
     * 把消息 content 解析成本地文件路径，并做目录穿越防护。
     * 只接受 {@code /images/} 前缀，其他（CQ 码、http URL、占位符）一律返回 null。
     */
    public Path resolveLocalFile(String content) {
        if (content == null) {
            return null;
        }
        String value = content.trim();
        if (!value.startsWith("/images/")) {
            return null;
        }
        String sub = value.substring("/images/".length());
        if (sub.isEmpty()) {
            return null;
        }
        try {
            Path base = Paths.get(mediaRoot).toAbsolutePath().normalize();
            Path target = base.resolve(sub).normalize();
            if (!target.startsWith(base) || !Files.isRegularFile(target)) {
                return null;
            }
            return target;
        } catch (Exception e) {
            log.debug("解析媒体路径失败: content={}, err={}", content, e.toString());
            return null;
        }
    }

    /** 对本地文件执行 ffprobe 取时长（秒）。文件不存在或失败返回 null。 */
    public Integer probe(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(
                    resolveProbeCommand(),
                    "-v", "error",
                    "-show_entries", "format=duration",
                    "-of", "default=noprint_wrappers=1:nokey=1",
                    file.toAbsolutePath().toString());
            builder.redirectErrorStream(true);
            process = builder.start();
            String line;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                line = reader.readLine();
            }
            if (!process.waitFor(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                log.debug("ffprobe 超时，放弃探测: {}", file);
                return null;
            }
            return parseDurationOutput(line);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("探测媒体时长被中断: file={}", file);
            return null;
        } catch (Exception e) {
            log.debug("探测媒体时长失败: file={}, err={}", file, e.toString());
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * 解析 ffprobe 的 duration 输出（秒，可能带小数）；无法解析返回 null。
     * 抽成静态方法便于单测，避免测试依赖本机 ffprobe。
     */
    static Integer parseDurationOutput(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || "N/A".equalsIgnoreCase(value)) {
            return null;
        }
        try {
            double seconds = Double.parseDouble(value);
            if (!Double.isFinite(seconds) || seconds <= 0) {
                return null;
            }
            long rounded = Math.round(seconds);
            if (rounded < 1) {
                rounded = 1; // 几百毫秒的短语音显示 1" 好过显示 0"
            }
            if (rounded > MAX_DURATION_SECONDS) {
                return null;
            }
            return (int) rounded;
        } catch (NumberFormatException e) {
            log.debug("ffprobe 输出不是数字，按缺失处理: raw={}", raw);
            return null;
        }
    }

    /**
     * ffprobe 可执行文件：显式配置 > ffmpeg 同目录的 ffprobe > PATH 中的 ffprobe。
     * Windows 下 ffmpeg 路径形如 {@code D:/.../runtime/ffmpeg.exe}，同目录一般自带 ffprobe.exe。
     */
    String resolveProbeCommand() {
        if (probePathConfig != null && !probePathConfig.isBlank()) {
            return probePathConfig.trim();
        }
        if (ffmpegPath != null && !ffmpegPath.isBlank()) {
            File ffmpeg = new File(ffmpegPath.trim());
            String name = ffmpeg.getName();
            String probeName = name.replaceFirst("(?i)ffmpeg", "ffprobe");
            if (!probeName.equals(name) && ffmpeg.getParentFile() != null) {
                File sibling = new File(ffmpeg.getParentFile(), probeName);
                if (sibling.isFile()) {
                    return sibling.getAbsolutePath();
                }
            }
        }
        return "ffprobe";
    }
}
