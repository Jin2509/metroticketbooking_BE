package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.metroticket_api.external.MapItem;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient.PlaceCandidate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Hồi quy cho các lỗi logic của ChatbotService (hết hạn xác nhận, đánh số lựa chọn, lỗi ngoài dự kiến). */
class ChatbotServiceLogicTest {

    private static final Instant NOW = Instant.parse("2026-11-23T03:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final UUID userId = UUID.randomUUID();

    private ChatSession session;
    private ChatSessionRepository sessions;
    private ChatMessageRepository messages;
    private ChatFaqSearchService faqSearch;
    private GeminiChatClient gemini;
    private ChatbotTools tools;
    private ChatbotService chatbot;

    @BeforeEach
    void setUp() {
        session = new ChatSession(userId, NOW);
        sessions = mock(ChatSessionRepository.class);
        messages = mock(ChatMessageRepository.class);
        faqSearch = mock(ChatFaqSearchService.class);
        gemini = mock(GeminiChatClient.class);
        tools = mock(ChatbotTools.class);
        when(sessions.findByIdAndUserId(12L, userId)).thenReturn(Optional.of(session));
        when(messages.findBySessionIdOrderByIdDesc(any(), any())).thenReturn(List.of());
        when(messages.save(any(ChatMessage.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(sessions.save(any(ChatSession.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(tools.declarations()).thenReturn(List.of());
        chatbot = new ChatbotService(sessions, messages, faqSearch, gemini, tools,
                Clock.fixed(NOW, ZoneOffset.UTC), json, new SimpleMeterRegistry());
    }

    @Test
    void expiredConfirmationDoesNotHijackANewUnrelatedQuestion() throws Exception {
        PlaceCandidate place = new PlaceCandidate("Landmark 81", "Landmark 81, Bình Thạnh",
                new BigDecimal("10.795"), new BigDecimal("106.722"), 0.6);
        session.setPendingPlaceResolution(json.writeValueAsString(
                new PendingPlaceResolution(List.of(place), "ga gần Landmark 81", NOW.minusSeconds(60))),
                NOW.minusSeconds(60));
        ChatFaq faq = new ChatFaq("FARE", "Giá vé lượt bao nhiêu?", "Giá vé lượt từ 7.000đ.", null, userId, NOW);
        when(faqSearch.search("Giá vé lượt bao nhiêu?")).thenReturn(List.of(faq));
        when(gemini.available()).thenReturn(false);

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "Giá vé lượt bao nhiêu?");

        assertThat(answer.answer()).isEqualTo("Giá vé lượt từ 7.000đ.");
        assertThat(session.getPendingPlaceResolution()).isNull();
    }

    @Test
    void clarificationNumberingMatchesStoredCandidatesWhenSomeChoicesAreInvalid() throws Exception {
        when(gemini.available()).thenReturn(true);
        when(faqSearch.search(anyString())).thenReturn(List.of());
        JsonNode functionCall = json.readTree("""
                {"role":"model","parts":[{"functionCall":{"name":"find_place_and_nearest_stations",
                  "args":{"place_name":"chợ"}}}]}""");
        when(gemini.generate(anyString(), any(), any())).thenReturn(functionCall);

        Map<String, Object> noCoordinates = new LinkedHashMap<>();
        noCoordinates.put("name", "Chợ không tọa độ");
        noCoordinates.put("address", "Chợ không tọa độ, Quận 3");
        Map<String, Object> chợBếnThành = choice("Chợ Bến Thành", "Chợ Bến Thành, Quận 1", 10.772, 106.698);
        Map<String, Object> chợLớn = choice("Chợ Lớn", "Chợ Lớn, Quận 5", 10.750, 106.660);
        when(tools.execute(eq("find_place_and_nearest_stations"), any(), eq(userId))).thenReturn(Map.of("result",
                Map.of("status", "CLARIFICATION_REQUIRED", "choices", List.of(noCoordinates, chợBếnThành, chợLớn))));

        ChatbotService.Answer clarification = chatbot.ask(userId, 12L, "ga gần chợ");

        assertThat(clarification.answer())
                .contains("1. Chợ Bến Thành, Quận 1")
                .contains("2. Chợ Lớn, Quận 5")
                .doesNotContain("Chợ không tọa độ");
        assertThat(clarification.actionCalled()).isEqualTo("find_place_and_nearest_stations");

        when(tools.resolveSelectedPlace(any())).thenAnswer(invocation -> {
            PlaceCandidate selected = invocation.getArgument(0);
            return Map.of("status", "RESOLVED", "nearestStations",
                    List.of(Map.of("name", "Ga của " + selected.name(), "distanceMeters", 300)));
        });
        ChatbotService.Answer selected = chatbot.ask(userId, 12L, "2");

        assertThat(selected.answer()).contains("Chợ Lớn, Quận 5").contains("Ga của Chợ Lớn");
    }

    @Test
    void unexpectedRuntimeFailureFallsBackInsteadOfFailingTheRequest() throws Exception {
        when(gemini.available()).thenReturn(true);
        when(faqSearch.search(anyString())).thenReturn(List.of());
        when(gemini.generate(anyString(), any(), any())).thenThrow(new IllegalStateException("boom"));

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "Tàu chạy lúc mấy giờ?");

        assertThat(answer.answer()).isEqualTo(ChatbotService.UNAVAILABLE);
        verify(messages, org.mockito.Mockito.times(2)).save(any(ChatMessage.class));
    }

    @Test
    void confirmedPlaceStillAnswersWhenStationLookupFails() throws Exception {
        PlaceCandidate place = new PlaceCandidate("Landmark 81", "Landmark 81, Bình Thạnh",
                new BigDecimal("10.795"), new BigDecimal("106.722"), 0.6);
        session.setPendingPlaceResolution(json.writeValueAsString(
                new PendingPlaceResolution(List.of(place), "ga gần Landmark 81", NOW.plusSeconds(60))),
                NOW.plusSeconds(60));
        when(tools.resolveSelectedPlace(place)).thenThrow(new IllegalStateException("db down"));

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "đúng rồi");

        assertThat(answer.answer()).contains("Landmark 81").contains("chưa lấy được thông tin ga");
        assertThat(session.getPendingPlaceResolution()).isNull();
        verify(gemini, never()).generate(any(), any(), any());
    }

    @Test
    void outOfRangeChoiceKeepsPendingStateAndRepeatsOptions() throws Exception {
        PlaceCandidate place = new PlaceCandidate("Landmark 81", "Landmark 81, Bình Thạnh",
                new BigDecimal("10.795"), new BigDecimal("106.722"), 0.6);
        session.setPendingPlaceResolution(json.writeValueAsString(
                new PendingPlaceResolution(List.of(place), "ga gần Landmark 81", NOW.plusSeconds(60))),
                NOW.plusSeconds(60));

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "chọn 5");

        assertThat(answer.answer()).contains("Lựa chọn chưa hợp lệ").contains("1. Landmark 81, Bình Thạnh");
        assertThat(session.getPendingPlaceResolution()).isNotNull();
        verify(tools, never()).resolveSelectedPlace(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void selectingAPlaceContinuesTheOriginalQuestionWithTheConfirmedPlace() throws Exception {
        PlaceCandidate place = new PlaceCandidate("Landmark 81", "Landmark 81, Bình Thạnh",
                new BigDecimal("10.795"), new BigDecimal("106.722"), 0.4);
        session.setPendingPlaceResolution(json.writeValueAsString(new PendingPlaceResolution(List.of(place),
                "Đi từ Bến Thành đến Landmark 81 giá vé bao nhiêu?", NOW.plusSeconds(60), "Landmark 81", List.of())),
                NOW.plusSeconds(60));
        when(tools.resolveSelectedPlace(place)).thenReturn(Map.of(
                "status", "RESOLVED",
                "nearestStations", List.of(Map.of("name", "Tân Cảng", "distanceMeters", 650)),
                ChatbotTools.MAP_ITEMS_KEY, List.of(MapItem.place("Landmark 81", "Landmark 81, Bình Thạnh",
                        place.latitude(), place.longitude()))));
        when(gemini.available()).thenReturn(true);
        when(faqSearch.search(anyString())).thenReturn(List.of());
        when(gemini.generate(anyString(), any(), any())).thenReturn(json.readTree("""
                {"role":"model","parts":[{"text":"Từ Bến Thành đến Tân Cảng giá 9.000đ."}]}"""));

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "1");

        assertThat(answer.answer()).isEqualTo("Từ Bến Thành đến Tân Cảng giá 9.000đ.");
        assertThat(answer.mapItems()).extracting(MapItem::type).containsExactly(MapItem.Type.PLACE);
        org.mockito.ArgumentCaptor<List<Object>> contents = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(gemini).generate(anyString(), contents.capture(), any());
        String prompt = String.valueOf(contents.getValue().get(contents.getValue().size() - 2));
        assertThat(prompt).contains("Đi từ Bến Thành đến Landmark 81")
                .contains("Người dùng đã xác nhận địa danh")
                .contains("Tân Cảng")
                .doesNotContain(ChatbotTools.MAP_ITEMS_KEY);
        assertThat(session.getPendingPlaceResolution()).isNull();
    }

    @Test
    void aNewQuestionMentioningTheCityDoesNotSelectAPendingPlace() {
        PlaceCandidate place = new PlaceCandidate("Chợ Lớn", "Chợ Lớn, Quận 5, Hồ Chí Minh",
                new BigDecimal("10.750"), new BigDecimal("106.660"), 0.4);
        assertThat(ChatbotService.matchesCandidate("Hồ Chí Minh", place)).isFalse();
        assertThat(ChatbotService.matchesCandidate("quận 5", place)).isFalse();
        assertThat(ChatbotService.matchesCandidate("Chợ Lớn ở đâu?", place)).isFalse();
        assertThat(ChatbotService.matchesCandidate("chọn Chợ Lớn", place)).isTrue();
        assertThat(ChatbotService.matchesCandidate("cho lon", place)).isTrue();
    }

    @Test
    void unrelatedFaqIsNotReturnedAsFallbackAnswer() {
        ChatFaq faq = new ChatFaq("CARD", "Làm sao đăng ký vé sinh viên?", "Vào mục Sinh viên.", null, userId, NOW);
        when(faqSearch.search(anyString())).thenReturn(List.of(faq));
        when(gemini.available()).thenReturn(false);

        ChatbotService.Answer answer = chatbot.ask(userId, 12L, "Tàu có chở xe đạp không");

        assertThat(answer.answer()).startsWith(ChatbotService.UNAVAILABLE)
                .contains("Làm sao đăng ký vé sinh viên?")
                .doesNotContain("Vào mục Sinh viên.");
    }

    private static Map<String, Object> choice(String name, String address, double lat, double lon) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("name", name);
        choice.put("address", address);
        choice.put("latitude", new BigDecimal(Double.toString(lat)));
        choice.put("longitude", new BigDecimal(Double.toString(lon)));
        choice.put("confidence", 0.6);
        choice.put("nearestStations", List.of());
        return choice;
    }
}
