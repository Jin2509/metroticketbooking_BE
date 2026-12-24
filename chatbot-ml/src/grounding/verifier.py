"""Bước 6: kiểm tra câu trả lời trước khi gửi. Hàm thuần: không gọi mạng, không đọc DB. Danh sách rỗng là đạt."""
import re
from dataclasses import dataclass

from ..normalize.diacritics import flatten
from .extract import values

RULE_OF = {"UNSUPPORTED_VALUE": "R1", "UNSUPPORTED_ENTITY": "R1", "WRONG_PAIR": "R1", "NO_EVIDENCE": "R2",
           "MISSING_FORECAST_LABEL": "R5", "FORBIDDEN_PHRASE": "R6"}
SENTENCE = re.compile(r"(?<=[.!?;])\s+|\n+")


@dataclass(frozen=True)
class Violation:
    code: str
    detail: str

    @property
    def rule(self):
        return RULE_OF[self.code]


def verify(answer, evidence, question, settings):
    """`settings`: khối `verifier` trong configs/rules.yaml."""
    gazetteer, problems = evidence.gazetteer, []
    flat = flatten(answer)
    for phrase in settings["forbidden_phrases"]:
        # "không chắc chắn", "chưa chắc chắn" là nói đúng mực, không phải khẳng định tuyệt đối.
        if re.search(rf"(?<!khong )(?<!chua )(?<!\w){re.escape(flatten(phrase))}(?!\w)", flat):
            problems.append(Violation("FORBIDDEN_PHRASE", phrase))
    if evidence.forecast and not any(flatten(p) in flat for p in settings["forecast_required_phrases"]):
        problems.append(Violation("MISSING_FORECAST_LABEL", ""))

    asked = {code for m in gazetteer.mentions(question) for code in m.codes}
    has_facts = False
    for sentence in filter(None, (part.strip("\r") for part in SENTENCE.split(answer))):
        mentions = gazetteer.mentions(sentence, strict=True)
        found = values(sentence, [(m.start, m.end) for m in mentions])
        named = {code for m in mentions for code in m.codes}
        has_facts = has_facts or bool(found or named)
        for code in sorted(named - evidence.entities - asked):
            problems.append(Violation("UNSUPPORTED_ENTITY", gazetteer.name(code)))
        for value in found:
            facts = evidence.matching(value)
            if not facts:
                problems.append(Violation("UNSUPPORTED_VALUE", sentence[value.start:value.end].strip()))
            elif len(found) == 1 and len(mentions) == 1 and wrong_pair(facts, set(mentions[0].codes), evidence):
                problems.append(Violation("WRONG_PAIR", f"{gazetteer.name(mentions[0].codes[0])}: {sentence[value.start:value.end].strip()}"))
    if has_facts and not evidence.usable:
        problems.append(Violation("NO_EVIDENCE", ""))
    return list(dict.fromkeys(problems))


def wrong_pair(facts, entity, evidence):
    """Ga chỉ có trong câu hỏi thì không được gắn với giá trị; giá trị chỉ thuộc thực thể khác cũng sai."""
    if not entity & evidence.entities:
        return True
    return all(f.entities and not f.entities & entity for f in facts)
