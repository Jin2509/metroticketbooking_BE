"""Đọc giờ trong câu tiếng Việt đã `flatten`: "17h30", "17:30", "5 rưỡi chiều", "5h30 chiều", "7 giờ"."""
import re

CLOCK = re.compile(
    r"(?<![\d.,/:])(\d{1,2})\s*(?:(?::|h|gio\s*)([0-5]\d)(?::[0-5]\d)?\b|(?:h|gio)?\s*(ruoi)\b|(?:h|gio)\b)"
    r"(?:\s*phut)?(?:\s*(sang|trua|chieu|toi|dem)\b)?")


def clocks(flat):
    """Danh sách (giờ dạng HH:MM, vị trí đầu, vị trí cuối). Buổi chiều/tối cộng 12 khi giờ viết theo hệ 12."""
    found = []
    for match in CLOCK.finditer(flat):
        hour, minute = int(match[1]), int(match[2] or 0)
        if match[3]:
            minute = 30
        part = match[4]
        if part in ("chieu", "toi") and hour < 12 or part == "dem" and 6 <= hour < 12 or part == "trua" and hour < 4:
            hour += 12
        if hour <= 24:
            found.append((f"{hour % 24:02d}:{minute:02d}", match.start(), match.end()))
    return found
