package com.metroticket_api.chatbot;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chuẩn hoá câu chữ người dùng gõ cho chatbot: bỏ dấu, viết thường, mở rộng từ viết tắt/teencode thường gặp và
 * so khớp gần đúng (gõ sai một-hai ký tự). Dùng chung cho tra ga, tra tuyến và tra kho tri thức, để "bx mien dong",
 * "ĐHQG", "ben thanhh" hay "ko biet gia ve" đều được hiểu như câu gõ đầy đủ.
 */
final class ChatText {

    /** Viết tắt địa danh/giao thông: khớp theo nguyên từ trên chuỗi đã bỏ dấu. */
    private static final Map<String, String> PLACE_ABBREVIATIONS = Map.ofEntries(
            Map.entry("bx", "ben xe"),
            Map.entry("dh", "dai hoc"),
            Map.entry("dhqg", "dai hoc quoc gia"),
            Map.entry("bv", "benh vien"),
            Map.entry("cv", "cong vien"),
            Map.entry("sb", "san bay"),
            Map.entry("tsn", "tan son nhat"),
            Map.entry("cnc", "cong nghe cao"),
            Map.entry("kcnc", "khu cong nghe cao"),
            Map.entry("shtp", "khu cong nghe cao"),
            Map.entry("kdt", "khu do thi"),
            Map.entry("kdl", "khu du lich"),
            Map.entry("tp", "thanh pho"),
            Map.entry("tphcm", "thanh pho ho chi minh"),
            Map.entry("hcm", "ho chi minh"),
            Map.entry("sg", "sai gon"),
            Map.entry("ntp", "nha hat thanh pho"),
            Map.entry("vx", "vong xoay"),
            Map.entry("cho bt", "cho ben thanh"));

    /** Teencode/viết tắt hội thoại phổ biến. */
    private static final Map<String, String> CHAT_ABBREVIATIONS = Map.ofEntries(
            Map.entry("ko", "khong"),
            Map.entry("k", "khong"),
            Map.entry("kh", "khong"),
            Map.entry("hok", "khong"),
            Map.entry("khg", "khong"),
            Map.entry("dc", "duoc"),
            Map.entry("j", "gi"),
            Map.entry("bn", "bao nhieu"),
            Map.entry("bnhieu", "bao nhieu"),
            Map.entry("ntn", "nhu the nao"),
            Map.entry("mk", "minh"),
            Map.entry("mik", "minh"),
            Map.entry("tg", "thoi gian"),
            Map.entry("sv", "sinh vien"),
            Map.entry("hs", "hoc sinh"),
            Map.entry("trc", "truoc"),
            Map.entry("vs", "voi"),
            Map.entry("cx", "cung"),
            Map.entry("lm", "lam"),
            Map.entry("mn", "moi nguoi"),
            Map.entry("ae", "anh em"),
            Map.entry("ib", "nhan tin"));

    /** "q1", "q.3", "quan10" → "quan 1"... */
    private static final Pattern DISTRICT = Pattern.compile("\\bq\\s*(\\d{1,2})\\b");
    /** "ngã 6" → "ngã sáu": tên ga viết bằng chữ, người dùng hay gõ số. */
    private static final Pattern JUNCTION = Pattern.compile("\\bnga (\\d)\\b");
    private static final String[] DIGIT_WORDS = {"khong", "mot", "hai", "ba", "tu", "nam", "sau", "bay", "tam", "chin"};
    private static final Pattern LETTER_DIGIT = Pattern.compile("\\b(tuyen|line|metro|so)(\\d)");

    private ChatText() {
    }

    /** Bỏ dấu (kể cả đ), viết thường, chỉ giữ chữ-số, gộp khoảng trắng. */
    static String fold(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        return decomposed.replaceAll("[^a-z0-9]+", " ").trim().replaceAll("\\s+", " ");
    }

    /** {@link #fold} rồi mở rộng viết tắt địa danh, dùng cho tên ga/địa điểm. */
    static String placeKey(String value) {
        String folded = fold(value);
        Matcher district = DISTRICT.matcher(folded);
        folded = district.replaceAll("quan $1");
        folded = JUNCTION.matcher(folded).replaceAll(match -> "nga " + DIGIT_WORDS[match.group(1).charAt(0) - '0']);
        return expand(folded, PLACE_ABBREVIATIONS);
    }

    /** {@link #fold} rồi mở rộng cả teencode lẫn viết tắt địa danh, dùng cho câu hỏi tự do. */
    static String questionKey(String value) {
        String folded = LETTER_DIGIT.matcher(fold(value)).replaceAll("$1 $2");
        return expand(expand(DISTRICT.matcher(folded).replaceAll("quan $1"), CHAT_ABBREVIATIONS), PLACE_ABBREVIATIONS);
    }

    private static String expand(String folded, Map<String, String> dictionary) {
        if (folded.isEmpty()) {
            return folded;
        }
        String padded = " " + folded + " ";
        // Cụm nhiều từ trước, để "cho bt" không bị "bt" đơn lẻ chiếm trước.
        List<Map.Entry<String, String>> entries = new ArrayList<>(dictionary.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
        for (Map.Entry<String, String> entry : entries) {
            String key = fold(entry.getKey());
            padded = padded.replace(" " + key + " ", " " + entry.getValue() + " ");
            // Thay hai lần để bắt các từ liền kề nhau ("ko ko").
            padded = padded.replace(" " + key + " ", " " + entry.getValue() + " ");
        }
        return padded.trim().replaceAll("\\s+", " ");
    }

    /**
     * Hai từ coi là giống nhau khi trùng hẳn, hoặc đủ dài và chỉ lệch ít ký tự: từ 4–6 ký tự lệch 1, từ 7 ký tự trở
     * lên lệch 2. Từ ngắn phải khớp đúng để "ga" không thành "ba".
     */
    static boolean similarWord(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        int shorter = Math.min(a.length(), b.length());
        if (shorter < 4 || Math.abs(a.length() - b.length()) > 2) {
            return false;
        }
        int allowed = shorter >= 7 ? 2 : 1;
        return distance(a, b, allowed) <= allowed;
    }

    /** Levenshtein có cắt sớm khi vượt {@code limit}. */
    static int distance(String a, String b, int limit) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                rowMin = Math.min(rowMin, current[j]);
            }
            if (rowMin > limit) {
                return limit + 1;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    /** Mọi từ của {@code query} đều có từ gần giống trong {@code words} (mỗi từ chỉ dùng một lần). */
    static boolean coversFuzzy(List<String> words, List<String> query) {
        List<String> remaining = new ArrayList<>(words);
        for (String q : query) {
            int index = -1;
            for (int i = 0; i < remaining.size(); i++) {
                if (similarWord(remaining.get(i), q)) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                return false;
            }
            remaining.remove(index);
        }
        return true;
    }
}
