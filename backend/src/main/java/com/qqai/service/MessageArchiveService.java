package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.KbIndexService;
import com.qqai.kb.KbVectorSyncService;
import com.qqai.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 消息归档服务
 */
@Service
public class MessageArchiveService {

    private static final Logger log = LoggerFactory.getLogger(MessageArchiveService.class);

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private MessageColdArchiveService coldArchiveService;

    /** 归档后向量必须同步下架；纯单测未注入时由定时巡检兜底。 */
    @Autowired(required = false)
    private KbIndexService kbIndexService;

    @Autowired(required = false)
    private KbVectorSyncService kbVectorSyncService;

    @Value("${archive.days-before:90}")
    private int archiveDaysBefore;

    @Value("${file.storage.archive-path:./uploads/archive}")
    private String archivePath;

    /**
     * 每天凌晨2点执行「下架链」：先逻辑归档（标记 + JSON 导出），再交棒物理冷备。
     *
     * <p>刻意不加 {@code @Transactional}：冷备的 SELECT/INSERT/DELETE 在同一批行上取锁，
     * 若还在外层事务里就会锁等待甚至死锁。标记先各自提交，"有人在读旧列表"最多多看一秒，
     * 换的是不会卡住整条链。</p>
     */
    @Scheduled(cron = "${archive.cron:0 0 2 * * ?}")
    public void archiveOldMessages() {
        log.info("开始执行消息归档任务...");

        LocalDateTime cutoffDate = LocalDateTime.now().minusDays(archiveDaysBefore);

        // 查询需要归档的消息
        List<Message> oldMessages = messageRepository.findBySendTimeBeforeAndArchivedFalse(cutoffDate);

        if (oldMessages.isEmpty()) {
            log.info("没有需要归档的消息");
            runColdArchiveChain();
            return;
        }

        log.info("找到 {} 条需要归档的消息", oldMessages.size());

        // 按月份分组归档
        String currentMonth = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy_MM"));
        String archiveFileName = "messages_" + currentMonth + "_archive.json";

        // 归档到文件
        archiveToFile(oldMessages, archiveFileName);

        // 标记为已归档
        for (Message message : oldMessages) {
            message.setArchived(true);
        }
        messageRepository.saveAll(oldMessages);
        deleteVectors(oldMessages);

        log.info("消息归档完成，已归档 {} 条消息", oldMessages.size());
        runColdArchiveChain();
    }

    /**
     * 逻辑归档之后的物理搬迁。冷备开关关闭时是空操作；
     * 只看 {@code archived=1} 且超过冷备保留期的行（见 MessageColdArchiveService）。
     */
    private void runColdArchiveChain() {
        if (!coldArchiveService.isEnabled()) {
            return;
        }
        try {
            int moved = coldArchiveService.archiveAfterLogicalArchive();
            if (moved > 0) {
                log.info("下架链完成：{} 条已从热表移入 messages_archive", moved);
            }
        } catch (Exception e) {
            // 标记已各自提交；冷备失败不能把整条定时任务判成失败，否则监控会被噪音淹没。
            log.warn("下架链的物理冷备失败（标记已生效，下轮重试）：{}", e.getMessage());
        }
    }

    /**
     * 归档消息到文件
     */
    private void archiveToFile(List<Message> messages, String fileName) {
        try {
            // 确保归档目录存在
            File archiveDir = new File(archivePath);
            if (!archiveDir.exists()) {
                archiveDir.mkdirs();
            }
            
            File archiveFile = new File(archiveDir, fileName);
            
            try (FileWriter writer = new FileWriter(archiveFile, true)) {
                for (Message message : messages) {
                    String json = convertToJson(message);
                    writer.write(json + "\n");
                }
            }
            
            log.info("消息已归档到文件: {}", archiveFile.getAbsolutePath());
        } catch (IOException e) {
            log.error("归档消息失败: {}", e.getMessage());
            throw new RuntimeException("归档失败", e);
        }
    }

    /**
     * 将消息转换为 JSON 字符串。
     *
     * <p>这是一行一条的 JSONL，内容里的反斜杠/双引号/换行必须转义，否则整行不是合法 JSON；
     * 冷表才是逐列完整副本，这里只保留检索所需的六个字段。</p>
     */
    private String convertToJson(Message message) {
        return String.format(
            "{\"id\":%d,\"messageId\":\"%s\",\"groupId\":\"%s\",\"userQq\":\"%s\",\"content\":\"%s\",\"sendTime\":\"%s\"}",
            message.getId(),
            jsonEscape(message.getMessageId()),
            jsonEscape(message.getGroupId()),
            jsonEscape(message.getUserQq()),
            jsonEscape(message.getContent()),
            message.getSendTime() != null ? message.getSendTime().toString() : ""
        );
    }

    private static String jsonEscape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    /**
     * 手动触发归档（管理端「立即归档」）：与定时任务同一条链，先标记再交棒冷备。
     */
    public void manualArchive(int daysBefore) {
        LocalDateTime cutoffDate = LocalDateTime.now().minusDays(daysBefore);
        List<Message> oldMessages = messageRepository.findBySendTimeBeforeAndArchivedFalse(cutoffDate);

        if (!oldMessages.isEmpty()) {
            String archiveFileName = "messages_manual_" + System.currentTimeMillis() + "_archive.json";
            archiveToFile(oldMessages, archiveFileName);

            for (Message message : oldMessages) {
                message.setArchived(true);
            }
            messageRepository.saveAll(oldMessages);
            deleteVectors(oldMessages);
        }
        runColdArchiveChain();
    }

    private void deleteVectors(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<Long> ids = messages.stream().map(Message::getId).toList();
        if (kbVectorSyncService != null) {
            kbVectorSyncService.enqueueDeletes(ids);
        }
        if (kbIndexService == null) {
            return;
        }
        try {
            int deleted = kbIndexService.deleteByMessageIds(ids);
            if (deleted > 0) {
                log.info("归档消息向量已下架: messages={} chunks={}", messages.size(), deleted);
            }
        } catch (Exception e) {
            // 消息的 archived 状态已经提交，下一轮向量巡检会继续清理，不能阻断冷备链。
            log.warn("归档消息向量删除失败，等待巡检重试: messages={} err={}", messages.size(), e.getMessage());
        }
    }

    /**
     * 归档预检：只统计不落盘，让管理员在执行前看到影响面。
     *
     * @param daysBefore 归档多少天前的消息
     * @return messageCount / cutoff / archivePath / existingArchiveFiles
     */
    public ArchivePreview previewArchive(int daysBefore) {
        LocalDateTime cutoffDate = LocalDateTime.now().minusDays(daysBefore);
        long count = messageRepository.findBySendTimeBeforeAndArchivedFalse(cutoffDate).size();

        int existingFiles = 0;
        long existingBytes = 0L;
        File archiveDir = new File(archivePath);
        File[] files = archiveDir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    existingFiles++;
                    existingBytes += f.length();
                }
            }
        }
        return new ArchivePreview(count, cutoffDate, archiveDir.getAbsolutePath(), existingFiles, existingBytes);
    }

    /** 归档预检结果 */
    public static class ArchivePreview {
        private final long messageCount;
        private final LocalDateTime cutoff;
        private final String archivePath;
        private final int existingArchiveFiles;
        private final long existingArchiveBytes;

        public ArchivePreview(long messageCount, LocalDateTime cutoff, String archivePath,
                              int existingArchiveFiles, long existingArchiveBytes) {
            this.messageCount = messageCount;
            this.cutoff = cutoff;
            this.archivePath = archivePath;
            this.existingArchiveFiles = existingArchiveFiles;
            this.existingArchiveBytes = existingArchiveBytes;
        }

        public long getMessageCount() { return messageCount; }
        public LocalDateTime getCutoff() { return cutoff; }
        public String getArchivePath() { return archivePath; }
        public int getExistingArchiveFiles() { return existingArchiveFiles; }
        public long getExistingArchiveBytes() { return existingArchiveBytes; }
    }
}
