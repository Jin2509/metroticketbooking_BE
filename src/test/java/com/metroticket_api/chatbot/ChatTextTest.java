package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Chuẩn hoá câu chữ người dùng: bỏ dấu, viết tắt, teencode, gõ sai nhẹ. */
class ChatTextTest {

    @Test
    void foldsVietnameseIncludingDStroke() {
        assertThat(ChatText.fold("Ga Bến Thành — ĐHQG!")).isEqualTo("ga ben thanh dhqg");
        assertThat(ChatText.fold(null)).isEmpty();
    }

    @Test
    void expandsPlaceAbbreviationsAsWholeWords() {
        assertThat(ChatText.placeKey("BX Suối Tiên")).isEqualTo("ben xe suoi tien");
        assertThat(ChatText.placeKey("ĐHQG")).isEqualTo("dai hoc quoc gia");
        assertThat(ChatText.placeKey("Khu CNC")).isEqualTo("khu cong nghe cao");
        assertThat(ChatText.placeKey("SB TSN")).isEqualTo("san bay tan son nhat");
        assertThat(ChatText.placeKey("q1")).isEqualTo("quan 1");
        assertThat(ChatText.placeKey("Ngã 6 Cộng Hòa")).isEqualTo("nga sau cong hoa");
        assertThat(ChatText.placeKey("ngã 4 ga")).isEqualTo("nga tu ga");
        // Không thay giữa từ: "bxh" không phải "bến xe".
        assertThat(ChatText.placeKey("bxh")).isEqualTo("bxh");
    }

    @Test
    void expandsChatAbbreviationsForQuestions() {
        assertThat(ChatText.questionKey("ve sv bn tien z, ko biet")).isEqualTo("ve sinh vien bao nhieu tien z khong biet");
        assertThat(ChatText.questionKey("tuyến1 chạy mấy h")).startsWith("tuyen 1");
    }

    @Test
    void similarWordToleratesSmallTyposOnlyOnLongWords() {
        assertThat(ChatText.similarWord("thanhh", "thanh")).isTrue();
        assertThat(ChatText.similarWord("tieen", "tien")).isTrue();
        assertThat(ChatText.similarWord("ga", "ba")).isFalse();
        assertThat(ChatText.similarWord("duc", "dua")).isFalse();
        assertThat(ChatText.similarWord("thiem", "thanh")).isFalse();
        assertThat(ChatText.coversFuzzy(List.of("ben", "thanh"), List.of("ben", "thanhh"))).isTrue();
        assertThat(ChatText.coversFuzzy(List.of("thu", "duc"), List.of("thu", "thiem"))).isFalse();
    }

    @Test
    void faqQueryAddsUnaccentedAndExpandedVariants() {
        String query = ChatFaqSearchService.toTsQuery("Vé SV giá bn?", true);
        assertThat(query.split(" \\| ")).contains("vé", "ve", "sv", "sinh", "vien", "giá", "gia", "bao", "nhieu");
        assertThat(ChatFaqSearchService.toTsQuery("?", true)).isEmpty();
        // Cờ tắt (mặc định): chỉ các từ gốc, như trước.
        assertThat(ChatFaqSearchService.toTsQuery("Vé SV giá bn?")).isEqualTo("vé | sv | giá | bn");
        assertThat(ChatbotService.faqCoverage("Giá vé sinh viên", "gia ve sinh vien")).isEqualTo(1.0);
        assertThat(ChatbotService.faqCoverage("Giá vé không", "gia ve ko")).isLessThan(1.0);
        assertThat(ChatbotService.faqCoverage("Giá vé không", "gia ve ko", true)).isEqualTo(1.0);
    }
}
