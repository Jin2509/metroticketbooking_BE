"""Sửa lỗi gõ trên chữ không dấu: "tuyne" → "tuyen", "thanhh" → "thanh".

Chỉ sửa từ KHÔNG thể là một âm tiết tiếng Việt, và chỉ khi có đúng một từ trong từ điển cách nó một lỗi gõ. Từ gõ thiếu
mà vẫn thành âm tiết hợp lệ ("luong" → "luon") thì để nguyên: đoán ở đây dễ đổi nghĩa câu của khách.
"""
import re

ONSET = r"(?:ngh|ng|nh|ch|gh|gi|kh|ph|qu|th|tr|[bcdghklmnpqrstvx])?"
CLOSED = r"(?:uye|ie|ye|oa|oe|oo|ua|ue|uo|uy|[aeiouy])(?:ch|ng|nh|[cmnpt])"
OPEN = r"(?:oai|oao|oay|oeo|ieu|yeu|uay|uoi|uou|uya|uyu|ai|ao|au|ay|eo|eu|ia|iu|oa|oe|oi|ua|ue|ui|uo|uu|uy|[aeiouy])"
SYLLABLE = re.compile(f"{ONSET}(?:{CLOSED}|{OPEN})")


def words_in(patterns):
    """Các từ dài từ 4 chữ có trong những biểu thức từ khoá."""
    return {w for p in patterns for w in re.findall(r"[a-z]{4,}", re.sub(r"\\[a-zA-Z]", " ", p))}


def one_typo(a, b):
    """Thừa, thiếu, sai một phím hoặc đảo hai phím liền nhau."""
    if abs(len(a) - len(b)) > 1:
        return False
    i = next((i for i, (x, y) in enumerate(zip(a, b)) if x != y), min(len(a), len(b)))
    if len(a) == len(b):
        return a[i + 1:] == b[i + 1:] or a[i:i + 2] == b[i:i + 2][::-1] and a[i + 2:] == b[i + 2:]
    return a[i + 1:] == b[i:] if len(a) > len(b) else a[i:] == b[i + 1:]


def correct(key, vocabulary):
    def fix(match):
        word = match[0]
        if word in vocabulary or SYLLABLE.fullmatch(word):
            return word
        near = [v for v in vocabulary if one_typo(word, v)]
        return near[0] if len(near) == 1 else word
    return re.sub(r"[a-z]{4,}", fix, key)
