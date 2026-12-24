"""Bỏ dấu tiếng Việt. `fold` cùng cách làm với `ChatText.fold` của backend; `flatten` giữ nguyên độ dài chuỗi."""
import re
import unicodedata


def flatten(text):
    """Bỏ dấu, viết thường, giữ nguyên dấu câu và ĐỘ DÀI, để vị trí khớp trỏ đúng về chuỗi gốc (dạng NFC)."""
    result = []
    for char in unicodedata.normalize("NFC", text or ""):
        base = "d" if char in "đĐ" else next((c for c in unicodedata.normalize("NFD", char)
                                                if unicodedata.category(c) != "Mn"), " ")
        lowered = base.lower()
        result.append(lowered if len(lowered) == 1 else base)
    return "".join(result)


def fold(text):
    """Bỏ dấu, viết thường, chỉ giữ chữ-số, gộp khoảng trắng."""
    return re.sub(r"[^a-z0-9]+", " ", flatten(text)).strip()
