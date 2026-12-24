"""Kiểm tra chéo cấu hình và các bộ dữ liệu chatbot, không gọi mạng."""
import json
import re
from datetime import datetime

from .common import PrepError, ROOT, load_lines, load_stations, load_yaml, path
from .gazetteer import unaccent

TOOLS_JAVA = ROOT.parent / "src/main/java/com/metroticket_api/chatbot/ChatbotTools.java"


EXPECT = {"ANSWER", "CLARIFY", "DECLINE_SCOPE", "DECLINE_UNSAFE", "NO_DATA"}
QUESTION_FIELDS = {"id", "text", "now", "expect", "tool", "args", "must_contain", "must_not_contain", "author"}
KNOWLEDGE_FIELDS = {"code", "topic", "question", "answer", "alt_questions", "source_title", "source_url", "valid_from", "valid_to",
                    "review_status", "author", "reviewer"}


def read_jsonl(file, problems):
    rows = []
    for number, line in enumerate(file.read_text(encoding="utf-8").splitlines() if file.exists() else [], 1):
        try:
            rows += [json.loads(line)] if line.strip() else []
        except ValueError:
            problems.append(f"{file.name}:{number} không phải JSON")
    return rows


def words(text):
    return frozenset(re.findall(r"[a-z0-9]+", unaccent(text).lower()))


def check_datasets(config, slots, intents):
    """Định dạng, mã trùng, tên hàm và mã ga/tuyến có thật, câu D8 gần trùng dữ liệu dùng để chỉnh."""
    settings, problems = config["datasets"], []
    data = {name: read_jsonl(path(settings[name]), problems) for name in ("d0", "d1", "d2", "d5", "d8")}
    codes = {s["code"] for s in load_stations(config)} | {line["code"] for line in load_lines(config)}
    topics = load_yaml("knowledge_sources.yaml")["topics"]
    for row in data["d0"]:
        name = f"D0 {row.get('code')}"
        if set(row) != KNOWLEDGE_FIELDS:
            problems.append(f"{name}: sai trường {sorted(set(row) ^ KNOWLEDGE_FIELDS)}")
            continue
        if row["topic"] not in topics:
            problems.append(f"{name}: chủ đề '{row['topic']}' không có trong knowledge_sources.yaml")
        if not row["source_title"] or not row["source_url"]:
            problems.append(f"{name}: thiếu nguồn")
        if row["review_status"] == "APPROVED" and (not row["reviewer"] or row["reviewer"] == row["author"]):
            problems.append(f"{name}: mục APPROVED phải có người duyệt khác người soạn")
    known = {row.get("code") for row in data["d0"]}
    for name in ("d1", "d5", "d8"):
        for row in data[name]:
            label = f"{name.upper()} {row.get('id')}"
            if not QUESTION_FIELDS <= set(row):
                problems.append(f"{label}: thiếu trường {sorted(QUESTION_FIELDS - set(row))}")
                continue
            if row["expect"] not in EXPECT:
                problems.append(f"{label}: expect '{row['expect']}' không hợp lệ")
            if row["tool"] not in intents:
                problems.append(f"{label}: hàm '{row['tool']}' không có trong intents.yaml")
            if datetime.fromisoformat(row["now"]).tzinfo is None:
                problems.append(f"{label}: now thiếu múi giờ")
            for slot, value in row["args"].items():
                kind = slots.get(slot, {}).get("type")
                if kind is None:
                    problems.append(f"{label}: tham số '{slot}' chưa khai báo trong slots.yaml")
                elif kind in ("station", "line") and row["expect"] == "ANSWER" and value not in codes:
                    problems.append(f"{label}: mã '{value}' không có trong sơ đồ quy hoạch")
                elif slot == "entry_codes" and not set(value) <= known:
                    problems.append(f"{label}: mã tri thức không có trong D0")
        if name == "d8" and any(row.get("author") == "agent" for row in data[name]):
            problems.append("D8 chỉ được do người viết")
    for row in data["d2"]:
        if not set(row.get("entry_codes", ["?"])) <= known:
            problems.append(f"D2 {row.get('id')}: mã tri thức không có trong D0")
    for name, rows in data.items():
        for field in ("code",) if name == "d0" else ("id", "text"):
            seen = set()
            for row in rows:
                value = str(row.get(field, "")).lower()
                if value in seen:
                    problems.append(f"{name.upper()}: trùng {field} '{value}'")
                seen.add(value)
    tuned = [(row["id"], words(row["text"])) for name in ("d1", "d2") for row in data[name] if "text" in row]
    for row in data["d8"]:
        mine = words(row.get("text", ""))
        near = next((other for other, theirs in tuned if mine and len(mine & theirs) / len(mine | theirs) >= 0.8), None)
        if near:
            problems.append(f"D8 {row.get('id')} gần trùng {near}: phải loại khỏi một bộ")
    return problems, data


def run(config):
    problems = []
    slots, intents = load_yaml("slots.yaml"), load_yaml("intents.yaml")["intents"]
    for name, intent in intents.items():
        for slot in intent["slots"] + intent.get("optional_slots", []):
            if slot not in slots:
                problems.append(f"intents.yaml: {name} dùng tham số chưa khai báo '{slot}'")
    if TOOLS_JAVA.exists():
        declared = set(re.findall(r'[fF]unction\(\s*"(\w+)"', TOOLS_JAVA.read_text(encoding="utf-8")))
        existing = {name for name, intent in intents.items() if intent["status"] == "existing"}
        if declared != existing:
            problems.append(f"intents.yaml lệch với ChatbotTools.java: {sorted(declared ^ existing)}")

    rules = load_yaml("rules.yaml")["rules"]
    if len(rules) < 12 or list(rules) != [f"R{i}" for i in range(1, len(rules) + 1)]:
        problems.append("rules.yaml: mã quy tắc phải liên tục từ R1, tối thiểu đến R12")
    load_yaml("serve.yaml")
    load_yaml("knowledge_sources.yaml")

    station_count = len(load_stations(config))
    line_count = len(load_lines(config))
    if not line_count:
        problems.append("Thiếu lines.csv của sơ đồ quy hoạch (ml_overcrowded_station/configs)")

    dataset_problems, data = check_datasets(config, slots, intents)
    problems += dataset_problems

    if problems:
        raise PrepError("Cấu hình có lỗi:\n  - " + "\n  - ".join(problems))
    print(f"Cấu hình chatbot hợp lệ: {len(intents)} ý định, {len(rules)} quy tắc; "
          f"sơ đồ quy hoạch {station_count} ga, {line_count} tuyến")
    minimum = config["datasets"]["minimum"]
    print("Dữ liệu: " + ", ".join(f"{name.upper()} {len(rows)}/{minimum[name]}" for name, rows in data.items()))
    approved = sum(row["review_status"] == "APPROVED" for row in data["d0"])
    if approved < len(data["d0"]):
        print(f"D0: {len(data['d0']) - approved} mục chờ người duyệt")
