package com.qqai.repository;

import com.qqai.entity.MessageReaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MessageReactionRepository extends JpaRepository<MessageReaction, Long> {

    List<MessageReaction> findByMessageDbIdIn(Collection<Long> messageDbIds);

    Optional<MessageReaction> findByMessageDbIdAndEmojiIdAndUserQq(Long messageDbId, String emojiId, String userQq);
}
