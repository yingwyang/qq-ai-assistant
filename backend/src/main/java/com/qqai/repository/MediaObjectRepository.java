package com.qqai.repository;

import com.qqai.entity.MediaObject;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MediaObjectRepository extends JpaRepository<MediaObject, Long> {
    Optional<MediaObject> findFirstByGroupIdAndMediaTypeAndContentHash(String groupId, String mediaType, String contentHash);
}
