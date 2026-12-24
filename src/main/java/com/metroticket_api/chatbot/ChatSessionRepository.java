package com.metroticket_api.chatbot;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatSessionRepository extends JpaRepository<ChatSession, Long> {

    Optional<ChatSession> findByIdAndUserId(Long id, UUID userId);

    /** Phiên có tin nhắn từ mốc thời gian, mới nhất trước (màn quản trị). */
    List<ChatSession> findByLastMessageAtGreaterThanEqualOrderByLastMessageAtDesc(Instant since, Pageable pageable);
}
