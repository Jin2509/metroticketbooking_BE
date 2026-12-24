package com.metroticket_api.chatbot;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.chatbot.ChatMessage.Feedback;
import com.metroticket_api.chatbot.ChatMessage.Outcome;
import com.metroticket_api.chatbot.ChatMessage.Sender;
import com.metroticket_api.user.User;
import com.metroticket_api.user.UserRepository;

/**
 * Quản trị chatbot (UC14): thống kê chất lượng trả lời, lịch sử hội thoại và danh sách câu hỏi chatbot chưa trả lời
 * tốt (không trả lời được, phải dùng FAQ dự phòng, hoặc bị đánh giá không hài lòng) để Admin bổ sung kho tri thức.
 *
 * <p>Số liệu tính từ bảng chatbot_session/chatbot_message trong cửa sổ {@code days} ngày gần nhất, có giới hạn số
 * dòng đọc để màn quản trị không quét cả bảng. Đọc nội dung một phiên cụ thể được ghi nhật ký vì là dữ liệu cá nhân.
 */
@Service
public class ChatbotAdminService {

    static final int MAX_DAYS = 90;
    static final int MAX_MESSAGES = 50_000;
    static final int MAX_SESSIONS = 2_000;
    private static final int MAX_UNANSWERED = 100;
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    public enum SessionFlag { ALL, UNANSWERED, DISLIKED }

    public record Stats(LocalDate from, LocalDate to, int days, long sessions, long questions, long botReplies,
            long answered, long clarifications, long faqFallbacks, long unavailable, long likes, long dislikes,
            double answerRate, double satisfactionRate, Long avgResponseMs, Long p95ResponseMs,
            List<DailyStat> daily, List<ActionStat> topActions, boolean truncated) {
    }

    public record DailyStat(LocalDate date, long questions, long unanswered, long dislikes) {
    }

    public record ActionStat(String action, long count) {
    }

    public record SessionSummary(Long id, UUID userId, String userName, String userEmail, Instant startedAt,
            Instant lastMessageAt, long questions, long unanswered, long likes, long dislikes, String lastQuestion) {
    }

    public record MessageDetail(Long id, Sender sender, String content, String actionCalled, Integer responseTimeMs,
            Outcome outcome, Feedback feedback, Instant createdAt) {
        static MessageDetail of(ChatMessage m) {
            return new MessageDetail(m.getId(), m.getSender(), m.getContent(), m.getActionCalled(),
                    m.getResponseTimeMs(), m.getOutcome(), m.getFeedback(), m.getCreatedAt());
        }
    }

    public record SessionDetail(SessionSummary session, List<MessageDetail> messages) {
    }

    /** Một câu hỏi (đã gộp các cách gõ giống nhau) mà chatbot trả lời chưa tốt. */
    public record UnansweredQuestion(String question, long count, String reason, Instant lastAskedAt,
            Long sessionId, String lastAnswer) {
    }

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final UserRepository users;
    private final AuditLogService audit;
    private final Clock clock;

    public ChatbotAdminService(ChatSessionRepository sessions, ChatMessageRepository messages, UserRepository users,
            AuditLogService audit, Clock clock) {
        this.sessions = sessions;
        this.messages = messages;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Stats stats(int days) {
        int window = window(days);
        Instant since = since(window);
        List<ChatMessage> list = recentMessages(since);
        List<ChatMessage> bot = list.stream().filter(m -> m.getSender() == Sender.BOT).toList();
        long questions = list.size() - bot.size();
        long answered = count(bot, Outcome.ANSWERED);
        long clarifications = count(bot, Outcome.CLARIFICATION);
        long faqFallbacks = count(bot, Outcome.FAQ_FALLBACK);
        long unavailable = count(bot, Outcome.UNAVAILABLE);
        long likes = bot.stream().filter(m -> m.getFeedback() == Feedback.LIKE).count();
        long dislikes = bot.stream().filter(m -> m.getFeedback() == Feedback.DISLIKE).count();
        List<Integer> latencies = bot.stream().map(ChatMessage::getResponseTimeMs).filter(Objects::nonNull)
                .sorted().toList();

        TreeMap<LocalDate, long[]> byDay = new TreeMap<>();
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        for (int i = window - 1; i >= 0; i--) {
            byDay.put(today.minusDays(i), new long[3]);
        }
        for (ChatMessage m : list) {
            long[] bucket = byDay.get(m.getCreatedAt().atZone(ZONE).toLocalDate());
            if (bucket == null) {
                continue;
            }
            if (m.getSender() == Sender.USER) {
                bucket[0]++;
            } else {
                if (isUnanswered(m)) {
                    bucket[1]++;
                }
                if (m.getFeedback() == Feedback.DISLIKE) {
                    bucket[2]++;
                }
            }
        }
        Map<String, Long> actions = new HashMap<>();
        for (ChatMessage m : bot) {
            if (m.getActionCalled() != null) {
                for (String action : m.getActionCalled().split(",")) {
                    if (!action.isBlank()) {
                        actions.merge(action.trim(), 1L, Long::sum);
                    }
                }
            }
        }
        long rated = likes + dislikes;
        long decided = answered + faqFallbacks + unavailable;
        return new Stats(today.minusDays(window - 1L), today, window,
                list.stream().map(ChatMessage::getSessionId).distinct().count(), questions, bot.size(),
                answered, clarifications, faqFallbacks, unavailable, likes, dislikes,
                decided == 0 ? 0 : round((double) answered / decided),
                rated == 0 ? 0 : round((double) likes / rated),
                latencies.isEmpty() ? null : Math.round(latencies.stream().mapToInt(Integer::intValue).average().orElse(0)),
                latencies.isEmpty() ? null : (long) percentile(latencies, 95),
                byDay.entrySet().stream().map(e -> new DailyStat(e.getKey(), e.getValue()[0], e.getValue()[1],
                        e.getValue()[2])).toList(),
                actions.entrySet().stream()
                        .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                        .limit(10)
                        .map(e -> new ActionStat(e.getKey(), e.getValue()))
                        .toList(),
                list.size() >= MAX_MESSAGES);
    }

    /**
     * Câu hỏi chatbot trả lời chưa tốt, gộp theo nội dung đã bỏ dấu/viết tắt, nhiều lần nhất trước. Admin dùng danh
     * sách này để thêm câu hỏi vào kho tri thức.
     */
    @Transactional(readOnly = true)
    public List<UnansweredQuestion> unanswered(int days) {
        List<ChatMessage> list = recentMessages(since(window(days)));
        Map<String, List<Pair>> groups = new LinkedHashMap<>();
        for (Pair pair : pairs(list)) {
            if (isUnanswered(pair.reply()) || pair.reply().getFeedback() == Feedback.DISLIKE) {
                String key = ChatText.questionKey(pair.question().getContent());
                if (!key.isBlank()) {
                    groups.computeIfAbsent(key, k -> new ArrayList<>()).add(pair);
                }
            }
        }
        return groups.values().stream()
                .map(group -> {
                    Pair last = group.get(group.size() - 1);
                    return new UnansweredQuestion(last.question().getContent(), group.size(), reason(last.reply()),
                            last.question().getCreatedAt(), last.question().getSessionId(), last.reply().getContent());
                })
                .sorted(Comparator.comparingLong(UnansweredQuestion::count).reversed()
                        .thenComparing(UnansweredQuestion::lastAskedAt, Comparator.reverseOrder()))
                .limit(MAX_UNANSWERED)
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<SessionSummary> sessions(int days, SessionFlag flag, String query, Pageable pageable) {
        Instant since = since(window(days));
        List<ChatSession> recent = sessions.findByLastMessageAtGreaterThanEqualOrderByLastMessageAtDesc(
                since, PageRequest.of(0, MAX_SESSIONS));
        Map<Long, List<ChatMessage>> bySession = recentMessages(since).stream()
                .collect(Collectors.groupingBy(ChatMessage::getSessionId));
        Map<UUID, User> owners = owners(recent.stream().map(ChatSession::getUserId).collect(Collectors.toSet()));
        String q = query == null ? "" : ChatText.fold(query);
        List<SessionSummary> rows = recent.stream()
                .map(session -> summary(session, bySession.getOrDefault(session.getId(), List.of()), owners))
                .filter(row -> switch (flag == null ? SessionFlag.ALL : flag) {
                    case ALL -> true;
                    case UNANSWERED -> row.unanswered() > 0;
                    case DISLIKED -> row.dislikes() > 0;
                })
                .filter(row -> q.isEmpty() || ChatText.fold(row.id() + " " + nullToEmpty(row.userName()) + " "
                        + nullToEmpty(row.userEmail()) + " " + nullToEmpty(row.lastQuestion())).contains(q))
                .toList();
        int start = (int) Math.min(pageable.getOffset(), rows.size());
        int end = Math.min(start + pageable.getPageSize(), rows.size());
        return new PageImpl<>(rows.subList(start, end), pageable, rows.size());
    }

    /** Toàn bộ tin nhắn của một phiên; ghi nhật ký vì Admin đang đọc hội thoại của hành khách. */
    @Transactional
    public SessionDetail session(Long sessionId) {
        ChatSession session = sessions.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy phiên hội thoại"));
        List<ChatMessage> list = messages.findBySessionIdOrderByIdAsc(sessionId);
        audit.log("CHATBOT_SESSION_VIEWED", "chatbot_session", sessionId, "Xem nội dung hội thoại chatbot");
        return new SessionDetail(summary(session, list, owners(Set.of(session.getUserId()))),
                list.stream().map(MessageDetail::of).toList());
    }

    private SessionSummary summary(ChatSession session, List<ChatMessage> list, Map<UUID, User> owners) {
        User owner = owners.get(session.getUserId());
        String lastQuestion = null;
        long questions = 0;
        long unanswered = 0;
        long likes = 0;
        long dislikes = 0;
        for (ChatMessage m : list) {
            if (m.getSender() == Sender.USER) {
                questions++;
                lastQuestion = m.getContent();
            } else {
                unanswered += isUnanswered(m) ? 1 : 0;
                likes += m.getFeedback() == Feedback.LIKE ? 1 : 0;
                dislikes += m.getFeedback() == Feedback.DISLIKE ? 1 : 0;
            }
        }
        return new SessionSummary(session.getId(), session.getUserId(),
                owner == null ? null : owner.getFullName(), owner == null ? null : owner.getEmail(),
                session.getStartedAt(), session.getLastMessageAt(), questions, unanswered, likes, dislikes,
                lastQuestion);
    }

    private Map<UUID, User> owners(Collection<UUID> ids) {
        Map<UUID, User> result = new HashMap<>();
        if (!ids.isEmpty()) {
            users.findAllById(ids).forEach(user -> result.put(user.getId(), user));
        }
        return result;
    }

    private record Pair(ChatMessage question, ChatMessage reply) {
    }

    /** Ghép mỗi câu trả lời của bot với câu hỏi ngay trước nó trong cùng phiên. */
    private static List<Pair> pairs(List<ChatMessage> ordered) {
        Map<Long, ChatMessage> lastQuestion = new HashMap<>();
        List<Pair> result = new ArrayList<>();
        for (ChatMessage m : ordered) {
            if (m.getSender() == Sender.USER) {
                lastQuestion.put(m.getSessionId(), m);
            } else {
                ChatMessage question = lastQuestion.remove(m.getSessionId());
                if (question != null) {
                    result.add(new Pair(question, m));
                }
            }
        }
        return result;
    }

    static boolean isUnanswered(ChatMessage m) {
        return m.getOutcome() == Outcome.UNAVAILABLE || m.getOutcome() == Outcome.FAQ_FALLBACK;
    }

    private static String reason(ChatMessage reply) {
        if (reply.getOutcome() == Outcome.UNAVAILABLE) {
            return "UNAVAILABLE";
        }
        if (reply.getOutcome() == Outcome.FAQ_FALLBACK) {
            return "FAQ_FALLBACK";
        }
        return "DISLIKED";
    }

    private List<ChatMessage> recentMessages(Instant since) {
        return messages.findByCreatedAtGreaterThanEqualOrderByIdAsc(since, PageRequest.of(0, MAX_MESSAGES));
    }

    private Instant since(int days) {
        LocalDate first = LocalDate.now(clock.withZone(ZONE)).minusDays(days - 1L);
        return first.atStartOfDay(ZONE).toInstant().truncatedTo(ChronoUnit.SECONDS);
    }

    static int window(int days) {
        if (days < 1 || days > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    String.format(Locale.ROOT, "Số ngày thống kê phải từ 1 đến %d", MAX_DAYS));
        }
        return days;
    }

    private static long count(List<ChatMessage> bot, Outcome outcome) {
        return bot.stream().filter(m -> m.getOutcome() == outcome).count();
    }

    private static int percentile(List<Integer> sorted, int p) {
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
