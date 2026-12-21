package com.qqai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * qq-ai-assistant 与仓库外客户端（当前是 dsh-voice-read）共用的 GSV 协调协议。
 *
 * <p>GPT-SoVITS 的权重是实例级全局状态，而“切权重”和“合成”是两个独立 HTTP
 * 请求。仅靠双方各自的进程内锁或每次重载权重，仍可能按 A 切权重、B 切权重、
 * A 合成、B 合成的顺序交错。这里用端点级目录锁把整个逻辑请求串行化，并用同一
 * 锁保护共享状态文件，让双方都知道 GSV 当前加载的是哪个角色。</p>
 *
 * <p>JS 侧实现在 {@code dsh-plugins/dsh-voice-read/coordinator.js}，文件名与
 * JSON 字段必须保持一致。</p>
 */
final class GsvCrossProcessCoordinator {

    private static final Logger log = LoggerFactory.getLogger(GsvCrossProcessCoordinator.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OWNER_FILE = "owner.json";
    private static final int PROTOCOL_VERSION = 1;
    private static final long MIN_STALE_LOCK_MS = 100L;
    private static final long MIN_HEARTBEAT_MS = 10L;

    private static final ScheduledExecutorService HEARTBEAT_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "gsv-cross-client-heartbeat");
                thread.setDaemon(true);
                return thread;
            });

    private final Path coordinationDir;
    private final Path lockDir;
    private final Path stateFile;
    private final long staleLockMs;
    private final long heartbeatMs;
    private final String clientName;

    record SharedState(String character, String gptPath, String sovitsPath, long updatedAt) {
    }

    interface Lease extends AutoCloseable {
        @Override
        void close();
    }

    GsvCrossProcessCoordinator(Path coordinationDir,
                               String endpointUrl,
                               String clientName,
                               long staleLockMs,
                               long heartbeatMs) {
        if (coordinationDir == null) {
            throw new IllegalArgumentException("GSV 跨客户端协调目录不能为空");
        }
        this.coordinationDir = coordinationDir.toAbsolutePath().normalize();
        String key = endpointKey(endpointUrl);
        this.lockDir = this.coordinationDir.resolve(key + ".lock");
        this.stateFile = this.coordinationDir.resolve(key + ".state.json");
        this.staleLockMs = Math.max(MIN_STALE_LOCK_MS, staleLockMs);
        // 心跳间隔必须明显小于租约，防止活着的长合成被另一个进程误判为陈旧锁。
        this.heartbeatMs = Math.max(MIN_HEARTBEAT_MS,
                Math.min(heartbeatMs, Math.max(MIN_HEARTBEAT_MS, this.staleLockMs / 3)));
        this.clientName = (clientName == null || clientName.isBlank()) ? "unknown" : clientName.trim();
    }

    /**
     * Node 侧使用完全相同的 ASCII 归一化规则，生成跨语言一致的端点文件名。
     */
    static String endpointKey(String endpointUrl) {
        String raw = endpointUrl == null ? "" : endpointUrl.trim();
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        String key = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (key.isEmpty()) {
            throw new IllegalArgumentException("GSV 端点 URL 无法生成协调标识: " + endpointUrl);
        }
        return key;
    }

    Path lockDir() {
        return lockDir;
    }

    Path stateFile() {
        return stateFile;
    }

    /**
     * 获取跨进程端点锁。锁目录由操作系统原子创建，心跳文件避免长合成被判成陈旧锁。
     */
    Lease acquire(long timeoutMs) throws IOException {
        ensureCoordinationDir();
        long waitMs = Math.max(0L, timeoutMs);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs);
        String token = UUID.randomUUID().toString();
        long pid = ProcessHandle.current().pid();

        while (true) {
            try {
                Files.createDirectory(lockDir);
            } catch (FileAlreadyExistsException exists) {
                if (isStaleLock()) {
                    stealStaleLock();
                    continue;
                }
                if (System.nanoTime() >= deadline) {
                    throw new IllegalStateException("共享 GSV 锁等待超时（端点 " + lockDir.getFileName()
                            + "，超过 " + waitMs + "ms）");
                }
                sleepBeforeRetry();
                continue;
            }

            try {
                writeOwnerFile(lockDir, token, pid);
            } catch (IOException | RuntimeException e) {
                deleteLockDirectoryQuietly(lockDir);
                throw e;
            }

            ScheduledFuture<?> heartbeat = HEARTBEAT_EXECUTOR.scheduleAtFixedRate(
                    () -> touchOwnerFile(lockDir),
                    heartbeatMs,
                    heartbeatMs,
                    TimeUnit.MILLISECONDS);
            return new FileLease(lockDir, token, heartbeat);
        }
    }

    Optional<SharedState> readState() {
        if (!Files.isRegularFile(stateFile)) {
            return Optional.empty();
        }
        try {
            JsonNode root = MAPPER.readTree(stateFile.toFile());
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            String character = root.path("character").asText("");
            String gptPath = root.path("gptPath").asText("");
            String sovitsPath = root.path("sovitsPath").asText("");
            if (character.isBlank() || gptPath.isBlank() || sovitsPath.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new SharedState(
                    character,
                    gptPath,
                    sovitsPath,
                    root.path("updatedAt").asLong(0L)));
        } catch (IOException | RuntimeException e) {
            // 状态文件损坏时宁可重载权重，也不能把它当作“已加载”跳过切换。
            log.warn("读取 GSV 共享权重状态失败，将按未加载处理: {} ({})",
                    stateFile, e.getMessage());
            return Optional.empty();
        }
    }

    void writeState(String character, String gptPath, String sovitsPath) throws IOException {
        ensureCoordinationDir();
        ObjectNode root = MAPPER.createObjectNode();
        root.put("version", PROTOCOL_VERSION);
        root.put("character", character);
        root.put("gptPath", gptPath);
        root.put("sovitsPath", sovitsPath);
        root.put("updatedAt", System.currentTimeMillis());

        Path temp = coordinationDir.resolve("." + stateFile.getFileName() + ".tmp."
                + ProcessHandle.current().pid() + "." + UUID.randomUUID());
        try {
            Files.write(temp, MAPPER.writeValueAsBytes(root),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(temp, stateFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响已完成的原子替换。
            }
        }
    }

    void clearState() throws IOException {
        Files.deleteIfExists(stateFile);
    }

    boolean hasState() {
        return readState().isPresent();
    }

    private void ensureCoordinationDir() throws IOException {
        try {
            Files.createDirectories(coordinationDir);
        } catch (IOException e) {
            throw new IOException("无法创建 GSV 跨客户端协调目录: " + coordinationDir, e);
        }
    }

    private void writeOwnerFile(Path dir, String token, long pid) throws IOException {
        ObjectNode owner = MAPPER.createObjectNode();
        owner.put("version", PROTOCOL_VERSION);
        owner.put("token", token);
        owner.put("pid", pid);
        owner.put("client", clientName);
        owner.put("acquiredAt", System.currentTimeMillis());
        Files.write(dir.resolve(OWNER_FILE), MAPPER.writeValueAsBytes(owner),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private boolean isStaleLock() {
        try {
            if (!Files.exists(lockDir)) {
                return false;
            }
            Path owner = lockDir.resolve(OWNER_FILE);
            Path marker = Files.exists(owner) ? owner : lockDir;
            long modified = Files.getLastModifiedTime(marker).toMillis();
            return System.currentTimeMillis() - modified > staleLockMs;
        } catch (NoSuchFileException e) {
            log.debug("检查 GSV 陈旧锁时锁已消失: {}", lockDir);
            return false;
        } catch (IOException e) {
            log.debug("检查 GSV 陈旧锁失败: {}", e.getMessage());
            return false;
        }
    }

    private void stealStaleLock() {
        Path stale = coordinationDir.resolve(lockDir.getFileName() + ".stale."
                + ProcessHandle.current().pid() + "." + UUID.randomUUID());
        try {
            try {
                Files.move(lockDir, stale, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(lockDir, stale);
            }
        } catch (NoSuchFileException | FileAlreadyExistsException e) {
            log.debug("接管陈旧 GSV 锁时已被其他进程处理: {}", lockDir.getFileName());
            return;
        } catch (IOException e) {
            log.debug("接管陈旧 GSV 锁失败: {}", e.getMessage());
            return;
        }
        deleteDirectoryTree(stale);
        log.warn("已接管陈旧的 GSV 共享锁: {}", lockDir.getFileName());
    }

    private void touchOwnerFile(Path dir) {
        try {
            Path owner = dir.resolve(OWNER_FILE);
            if (Files.exists(owner)) {
                Files.setLastModifiedTime(owner, FileTime.from(Instant.now()));
            }
        } catch (IOException e) {
            log.debug("刷新 GSV 锁心跳失败: {}", e.getMessage());
        }
    }

    private static void sleepBeforeRetry() {
        try {
            Thread.sleep(50L + ThreadLocalRandom.current().nextLong(80L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待共享 GSV 锁时被中断", e);
        }
    }

    private static String readOwnerToken(Path ownerFile) {
        try {
            JsonNode root = MAPPER.readTree(ownerFile.toFile());
            return root == null ? "" : root.path("token").asText("");
        } catch (IOException | RuntimeException e) {
            log.debug("读取 GSV 锁持有者 token 失败: {} ({})", ownerFile, e.getMessage());
            return "";
        }
    }

    private static void deleteLockDirectoryQuietly(Path dir) {
        try {
            Files.deleteIfExists(dir);
        } catch (DirectoryNotEmptyException e) {
            deleteDirectoryTree(dir);
        } catch (IOException ignored) {
            // 陈旧锁由租约超时兜底接管。
        }
    }

    private static void deleteDirectoryTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.debug("清理 GSV 协调文件失败: {} ({})", path, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.debug("遍历陈旧 GSV 锁目录失败: {} ({})", root, e.getMessage());
        }
    }

    private final class FileLease implements Lease {
        private final Path dir;
        private final String token;
        private final ScheduledFuture<?> heartbeat;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private FileLease(Path dir, String token, ScheduledFuture<?> heartbeat) {
            this.dir = dir;
            this.token = token;
            this.heartbeat = heartbeat;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            heartbeat.cancel(false);
            Path owner = dir.resolve(OWNER_FILE);
            try {
                if (Files.exists(owner) && token.equals(readOwnerToken(owner))) {
                    Files.deleteIfExists(owner);
                    Files.deleteIfExists(dir);
                }
            } catch (DirectoryNotEmptyException e) {
                log.warn("释放 GSV 共享锁时目录非空，将按陈旧锁处理: {}", dir);
            } catch (IOException e) {
                log.warn("释放 GSV 共享锁失败，后续将按租约超时恢复: {} ({})", dir, e.getMessage());
            }
        }
    }
}
