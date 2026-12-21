package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.KbVectorSyncService;
import com.qqai.repository.MessageRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 将消息落库与向量同步任务登记放在同一个 MySQL 事务中。 */
@Service
public class MessageVectorPersistenceService {

    private final MessageRepository messageRepository;
    private final KbVectorSyncService vectorSyncService;

    public MessageVectorPersistenceService(MessageRepository messageRepository,
                                           KbVectorSyncService vectorSyncService) {
        this.messageRepository = messageRepository;
        this.vectorSyncService = vectorSyncService;
    }

    @Transactional
    public Message saveAndEnqueue(Message message) {
        Message saved = messageRepository.save(message);
        vectorSyncService.enqueueUpsert(saved.getId());
        return saved;
    }
}
