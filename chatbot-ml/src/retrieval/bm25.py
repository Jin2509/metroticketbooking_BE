"""Tìm mục tri thức bằng BM25 trên chữ không dấu. Điểm thô không so được giữa các câu hỏi, nên ngưỡng nhận là tỷ lệ
từ (có trọng số IDF) của câu hỏi được mục đó phủ."""
import json
import math
import re
from collections import Counter
from pathlib import Path

from ..normalize.teencode import question_key

ROOT = Path(__file__).resolve().parents[2]
STOP = set("la co khong thi ma va cua cho toi minh ban em anh chi a oi nhe nha voi duoc bi the nao gi hoi xin di den tu o nay do ay "
           "metro ga ad alo bot shop admin".split())


def tokens(text):
    return [w for w in re.findall(r"[a-z0-9]+", question_key(text)) if w not in STOP]


def load_knowledge(statuses, folder=ROOT / "data/processed/d0_knowledge"):
    """Mục tri thức theo trạng thái duyệt. Bản đưa ra cho khách chỉ được dùng APPROVED."""
    file = folder / "knowledge.jsonl"
    rows = [json.loads(line) for line in file.read_text(encoding="utf-8").splitlines() if line] if file.exists() else []
    return [row for row in rows if row["review_status"] in statuses]


class KnowledgeIndex:
    def __init__(self, entries, k1=1.2, b=0.75):
        self.entries, self.k1, self.b = entries, k1, b
        self.documents = [Counter(tokens(" ".join([e["question"], *e["alt_questions"], e["topic"].replace("_", " ")])) * 2
                                  + tokens(e["answer"])) for e in entries]
        # Mỗi cách hỏi đã soạn, để câu trùng cách hỏi thắng câu chỉ tình cờ có nhiều từ giống trong phần trả lời.
        self.phrases = [[set(tokens(p)) for p in (e["question"], *e["alt_questions"])] for e in entries]
        frequency = Counter(w for d in self.documents for w in d)
        self.idf = {w: math.log(1 + (len(entries) - n + 0.5) / (n + 0.5)) for w, n in frequency.items()}
        self.unknown = math.log(1 + len(entries) + 0.5)      # từ lạ kéo độ phủ xuống: câu hỏi nói về chuyện khác
        self.average = sum(sum(d.values()) for d in self.documents) / max(1, len(self.documents))

    def search(self, question, limit=3, min_coverage=0.0):
        """[(mục, độ phủ)] theo điểm BM25 giảm dần, chỉ giữ mục đạt độ phủ."""
        words = set(tokens(question))
        weight = sum(self.idf.get(w, self.unknown) for w in words)
        scored = []
        value = lambda group: sum(self.idf.get(w, self.unknown) for w in group)
        for entry, document, phrases in zip(self.entries, self.documents, self.phrases):
            length = sum(document.values()) / self.average
            hit = [w for w in words if w in document]
            score = sum(self.idf[w] * document[w] * (self.k1 + 1) / (document[w] + self.k1 * (1 - self.b + self.b * length)) for w in hit)
            coverage = sum(self.idf[w] for w in hit) / weight if weight else 0.0
            score *= 1 + max(value(words & p) / (value(words | p) or 1) for p in phrases)
            if hit and coverage >= min_coverage:
                scored.append((score, coverage, entry))
        scored.sort(key=lambda item: -item[0])
        return [(entry, coverage) for _, coverage, entry in scored[:limit]]
