package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.chatbot.ChatMessage.Feedback;
import com.metroticket_api.chatbot.ChatMessage.Outcome;
import com.metroticket_api.chatbot.ChatMessage.Sender;
import com.metroticket_api.user.UserRepository;

/** Thống kê và danh sách câu hỏi chưa trả lời tốt cho màn quản trị chatbot. */
class ChatbotAdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T05:00:00Z");
    private final UUID passenger = UUID.randomUUID();
    private ChatSessionRepository sessions;
    private ChatMessageRepository messages;
    private AuditLogService audit;
    private ChatbotAdminService service;

    @BeforeEach
    void setUp() {
        sessions = mock(ChatSessionRepository.class);
        messages = mock(ChatMessageRepository.class);
        audit = mock(AuditLogService.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findAllById(any())).thenReturn(List.of());
        service = new ChatbotAdminService(sessions, messages, users, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void statsCountOutcomesFeedbackAndLatency() {
        stubMessages(List.of(
                user(1L, "giá vé sinh viên", 0), bot(1L, "Vé SV 50%", Outcome.ANSWERED, Feedback.LIKE, 800, 1),
                user(1L, "tuyến 3A khi nào chạy", 2), bot(1L, "Xin lỗi...", Outcome.UNAVAILABLE, null, 200, 3),
                user(2L, "tuyen 3a khi nao chay?", 4), bot(2L, "FAQ", Outcome.FAQ_FALLBACK, Feedback.DISLIKE, 400, 5),
                user(2L, "ga nào?", 6), bot(2L, "Bạn muốn ga nào?", Outcome.CLARIFICATION, null, 100, 7)));

        ChatbotAdminService.Stats stats = service.stats(7);

        assertThat(stats.sessions()).isEqualTo(2);
        assertThat(stats.questions()).isEqualTo(4);
        assertThat(stats.answered()).isEqualTo(1);
        assertThat(stats.clarifications()).isEqualTo(1);
        assertThat(stats.faqFallbacks()).isEqualTo(1);
        assertThat(stats.unavailable()).isEqualTo(1);
        assertThat(stats.answerRate()).isEqualTo(0.333);
        assertThat(stats.satisfactionRate()).isEqualTo(0.5);
        assertThat(stats.p95ResponseMs()).isEqualTo(800L);
        assertThat(stats.daily()).hasSize(7);
        assertThat(stats.daily().get(6).questions()).isEqualTo(4);
        assertThat(stats.daily().get(6).unanswered()).isEqualTo(2);
    }

    @Test
    void unansweredQuestionsAreGroupedRegardlessOfDiacriticsAndRankedByFrequency() {
        stubMessages(List.of(
                user(1L, "giá vé sinh viên", 0), bot(1L, "ok", Outcome.ANSWERED, null, 10, 1),
                user(1L, "Tuyến 3A khi nào chạy", 2), bot(1L, "Xin lỗi", Outcome.UNAVAILABLE, null, 10, 3),
                user(2L, "tuyen 3a khi nao chay", 4), bot(2L, "FAQ", Outcome.FAQ_FALLBACK, null, 10, 5),
                user(2L, "gửi xe ở đâu", 6), bot(2L, "Sai", Outcome.ANSWERED, Feedback.DISLIKE, 10, 7)));

        List<ChatbotAdminService.UnansweredQuestion> result = service.unanswered(30);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).count()).isEqualTo(2);
        assertThat(result.get(0).question()).isEqualTo("tuyen 3a khi nao chay");
        assertThat(result.get(0).reason()).isEqualTo("FAQ_FALLBACK");
        assertThat(result.get(1).reason()).isEqualTo("DISLIKED");
    }

    @Test
    void sessionsCanBeFilteredToThoseWithUnansweredQuestions() {
        ChatSession good = session(1L);
        ChatSession bad = session(2L);
        when(sessions.findByLastMessageAtGreaterThanEqualOrderByLastMessageAtDesc(any(), any()))
                .thenReturn(List.of(good, bad));
        stubMessages(List.of(
                user(1L, "a", 0), bot(1L, "ok", Outcome.ANSWERED, null, 10, 1),
                user(2L, "b", 2), bot(2L, "lỗi", Outcome.UNAVAILABLE, null, 10, 3)));

        Page<ChatbotAdminService.SessionSummary> page = service.sessions(7,
                ChatbotAdminService.SessionFlag.UNANSWERED, null, PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).lastQuestion()).isEqualTo("b");
    }

    @Test
    void readingASessionIsAudited() {
        ChatSession one = session(5L);
        when(sessions.findById(5L)).thenReturn(Optional.of(one));
        when(messages.findBySessionIdOrderByIdAsc(5L)).thenReturn(List.of(user(5L, "hi", 0)));

        ChatbotAdminService.SessionDetail detail = service.session(5L);

        assertThat(detail.messages()).hasSize(1);
        verify(audit).log(eq("CHATBOT_SESSION_VIEWED"), eq("chatbot_session"), eq(5L), anyString());
    }

    @Test
    void rejectsOutOfRangeWindow() {
        assertThatThrownBy(() -> service.stats(0)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.stats(91)).isInstanceOf(ResponseStatusException.class);
    }

    private void stubMessages(List<ChatMessage> list) {
        when(messages.findByCreatedAtGreaterThanEqualOrderByIdAsc(any(), any())).thenReturn(list);
    }

    private ChatSession session(Long id) {
        ChatSession session = mock(ChatSession.class);
        when(session.getId()).thenReturn(id);
        when(session.getUserId()).thenReturn(passenger);
        when(session.getStartedAt()).thenReturn(NOW.minusSeconds(600));
        when(session.getLastMessageAt()).thenReturn(NOW.minusSeconds(60));
        return session;
    }

    private static ChatMessage user(Long sessionId, String content, int minute) {
        return new ChatMessage(sessionId, Sender.USER, content, null, null, NOW.minusSeconds(3600 - minute * 60L));
    }

    private static ChatMessage bot(Long sessionId, String content, Outcome outcome, Feedback feedback, int ms,
            int minute) {
        ChatMessage message = new ChatMessage(sessionId, Sender.BOT, content, "search_route", ms,
                NOW.minusSeconds(3600 - minute * 60L));
        message.markOutcome(outcome);
        if (feedback != null) {
            message.rate(feedback);
        }
        return message;
    }
}
