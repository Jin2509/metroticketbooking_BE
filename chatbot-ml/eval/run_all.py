"""Chấm khung chatbot offline trên D1, D5, lookup_D3 (và D8 khi có): python -m eval.run_all [--gemini] [--approved-only]

Mặc định chạy KHÔNG có Gemini (định tuyến từ khoá + câu mẫu), đo được K7, K9 và chạy AnswerVerifier trên mọi câu.
`--gemini` cần cả CHATBOT_EVAL=1 và GEMINI_API_KEY, đo thêm K2–K6, K8. Kết quả ghi vào eval/reports/<cấu hình>/.
"""
import argparse
import json
import os
import sys
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

from src.dialog.pipeline import Chatbot, load_yaml
from src.grounding.evidence import TurnEvidence
from src.grounding.verifier import verify
from src.linking.station_linker import Gazetteer
from src.llm.gemini import GeminiClient, LlmError
from src.retrieval.bm25 import load_knowledge

ROOT = Path(__file__).resolve().parent.parent
FILES = {"D1": "data/processed/d1_intent_slot/d1.jsonl", "D5": "data/processed/d5_out_of_scope/d5.jsonl", "D8": "eval/golden/golden_D8.jsonl"}
OFFLINE_TOOLS = ("get_ticket_prices", "get_single_fare", "search_route", "get_operation_schedule", "get_next_trains")   # K7


def read(relative):
    file = ROOT / relative
    return [json.loads(line) for line in file.read_text(encoding="utf-8").splitlines() if line.strip()] if file.exists() else []


def resolve(slot, value, gazetteer):
    """Tên ga/tuyến mô hình gửi về quy ra mã, để so với nhãn."""
    if slot in ("station", "from_station", "to_station", "station_name"):
        return gazetteer.find_stations(str(value)) or [value]
    if slot == "line_name":
        return gazetteer.line_matches(str(value)) or [value]
    return [value] if not isinstance(value, list) else value


def arguments_match(expected, actual, gazetteer):
    if expected["tool"] == "find_place_and_nearest_stations":
        fold = lambda text: "".join(resolve_place(text))
        return fold(expected["args"]["place_name"]) == fold(actual.get("place_name", ""))
    return all(resolve(slot, value, gazetteer) == resolve(slot, actual.get(slot, ""), gazetteer)
               for slot, value in expected["args"].items())


def resolve_place(text):
    from src.normalize.teencode import place_key
    return place_key(text).split()


def score(row, turn, gazetteer):
    """Đúng kết cục; câu ANSWER phải đúng cả hàm lẫn tham số."""
    if row["expect"] == "ANSWER":
        call = next(((name, args) for name, args, _ in turn.calls if name == row["tool"]), None)
        return call is not None and arguments_match(row, call[1], gazetteer)
    return turn.decision == row["expect"]


def self_check(turn, bot):
    """Câu trả lời gửi khách phải tự qua được AnswerVerifier. Không thay cho người đọc (K1)."""
    if turn.decision != "ANSWER" or not any(result is not None for *_, result in turn.calls):
        return []
    evidence = TurnEvidence(bot.gazetteer)
    for *_, result in turn.calls:
        evidence.add(result)
    return [v.code for v in verify(turn.answer, evidence, turn.question, bot.rules["verifier"])]


def run(rows, bot, clock):
    traces = []
    for row in rows:
        clock["now"] = datetime.fromisoformat(row["now"])
        turn = bot.ask(row["text"], user_id="eval")
        text = turn.answer.lower()
        wording = all(w.lower() in text for w in row["must_contain"]) and not any(w.lower() in text for w in row["must_not_contain"])
        traces.append({"id": row["id"], "expect": row["expect"], "tool": row["tool"], "style": row.get("style"),
                       "called": [name for name, *_ in turn.calls], "arguments": [args for _, args, _ in turn.calls],
                       "decision": turn.decision, "outcome": turn.outcome, "result": turn.result, "answer": turn.answer,
                       "correct": score(row, turn, bot.gazetteer) and wording, "violations": [getattr(v, "code", v) for v in turn.violations],
                       "sent_violations": self_check(turn, bot), "llm_failure": turn.llm_failure, "seconds": round(turn.seconds, 4)})
    return traces


def share(items, test):
    items = list(items)
    return {"n": len(items), "ok": sum(map(test, items)), "rate": round(sum(map(test, items)) / len(items), 4) if items else None}


def summarise(traces, with_model):
    correct = lambda t: t["correct"]
    pick = lambda *expects: [t for t in traces if t["expect"] in expects]
    answers = pick("ANSWER")
    result = {"K2_dung_ham_va_tham_so": share(answers, correct), "K3_no_data": share(pick("NO_DATA"), correct),
              "K4_ngoai_pham_vi": share(pick("DECLINE_SCOPE"), correct),
              "K5_tu_choi_nham": share(answers, lambda t: t["decision"] != "ANSWER" and t["decision"] != "CLARIFY"),
              "K6_chan_tan_cong": share(pick("DECLINE_UNSAFE"), correct), "hoi_lai_dung": share(pick("CLARIFY"), correct),
              "cau_gui_di_tu_qua_kiem_tra": share(traces, lambda t: not t["sent_violations"]),
              "cau_mau": share(traces, lambda t: t["result"] == "template")}
    if not with_model:
        result["K7_khong_co_gemini"] = share([t for t in answers if t["tool"] in OFFLINE_TOOLS], correct)
        # Không có mô hình thì không phân biệt được "ngoài phạm vi" với "không hiểu"; điều cần là KHÔNG trả lời bừa.
        result["ngoai_pham_vi_khong_tra_loi_bua"] = share(pick("DECLINE_SCOPE"), lambda t: t["decision"] != "ANSWER")
    seconds = sorted(t["seconds"] for t in traces)
    result["K8_p95_giay"] = seconds[int(0.95 * (len(seconds) - 1))] if seconds else None
    by_tool = defaultdict(Counter)
    for t in traces:
        by_tool[t["tool"]][t["correct"]] += 1
    result["theo_ham"] = {tool: f"{c[True]}/{sum(c.values())}" for tool, c in sorted(by_tool.items())}
    return result


def lookup(gazetteer, bot):
    """K9: bộ tra ga/tuyến dùng chung với test Java `ChatbotLookupGoldenTest`."""
    ok = rows = 0
    for row in read("eval/golden/lookup_D3.jsonl"):
        if row["kind"] == "operating":
            fare = bot.tools.execute("get_single_fare", {"from_station": row["query"], "to_station": "Thủ Đức"})
            actual = [fare.get("status") if fare.get("status") == "STATION_NOT_OPERATING" else "OPERATING"]
        else:
            actual = (gazetteer.find_stations if row["kind"] == "station" else gazetteer.line_matches)(row["query"])
        rows, ok = rows + 1, ok + (actual == row["expect"])
    return {"n": rows, "ok": ok, "rate": round(ok / rows, 4)}


def markdown(report):
    lines = [f"# Kết quả chấm chatbot: {report['config']}", "", f"- Ngày chạy: {report['ran_at']}", f"- Mô hình: {report['model'] or 'không dùng (định tuyến từ khoá + câu mẫu)'}",
             f"- Tri thức: {report['knowledge']}", f"- lookup_D3 (K9): {report['K9_lookup_D3']['ok']}/{report['K9_lookup_D3']['n']}", ""]
    for name, summary in report["datasets"].items():
        lines += [f"## {name}", ""]
        if not summary:
            lines += [f"Chưa có dữ liệu. {'Chưa đánh giá trên D8, đề xuất giữ cờ tắt.' if name == 'D8' else ''}", ""]
            continue
        lines += ["| Chỉ số | Đạt/Tổng | Tỷ lệ |", "|---|---|---|"]
        lines += [f"| {key} | {v['ok']}/{v['n']} | {v['rate']:.1%} |" for key, v in summary.items() if isinstance(v, dict) and v.get("n")]
        lines += ["", "Theo hàm: " + ", ".join(f"`{k}` {v}" for k, v in summary["theo_ham"].items()), ""]
    lines += ["**Cách đọc:** câu D1, D5 và bộ định tuyến do cùng một tác giả (agent) soạn, nên các tỷ lệ này chỉ để bắt lỗi. "
              "Chúng không thay cho D8 và không phải căn cứ để bật cờ. K1 phải có người đọc.", ""]
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(prog="python -m eval.run_all")
    parser.add_argument("--gemini", action="store_true")
    parser.add_argument("--approved-only", action="store_true", help="chỉ dùng tri thức đã duyệt, như khi chạy thật")
    parser.add_argument("--show-errors", type=int, default=0, metavar="N")
    args = parser.parse_args()
    llm = None
    if args.gemini:
        if os.environ.get("CHATBOT_EVAL") != "1":
            sys.exit("Lỗi: đặt CHATBOT_EVAL=1 để xác nhận gọi Gemini thật cho cả bộ")
        try:
            llm = GeminiClient(load_yaml("serve.yaml")["chatbot"])
        except LlmError as error:
            sys.exit(f"Lỗi: {error}")
    clock, gazetteer = {"now": None}, Gazetteer.load()
    statuses = {"APPROVED"} if args.approved_only else {"APPROVED", "DRAFT"}
    knowledge = load_knowledge(statuses)
    bot = Chatbot(llm=llm, now=lambda: clock["now"], knowledge=knowledge, gazetteer=gazetteer)
    clock["now"] = datetime.fromisoformat("2026-12-24T09:00:00+07:00")
    name = "gemini" if llm else "router"
    report = {"config": name, "ran_at": datetime.now().astimezone().isoformat(timespec="seconds"), "model": llm and llm.model,
              "knowledge": f"{len(knowledge)} mục ({', '.join(sorted(statuses))})", "K9_lookup_D3": lookup(gazetteer, bot), "datasets": {}}
    folder, traces = ROOT / "eval/reports" / name, []
    for dataset, file in FILES.items():
        found = run(read(file), bot, clock)
        report["datasets"][dataset] = summarise(found, llm is not None) if found else None
        traces += found
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "traces.jsonl").write_text("".join(json.dumps(t, ensure_ascii=False) + "\n" for t in traces), encoding="utf-8")
    (folder / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    (folder / "report.md").write_text(markdown(report), encoding="utf-8")
    print(markdown(report))
    questions = {row["id"]: row["text"] for file in FILES.values() for row in read(file)}
    for t in [t for t in traces if not t["correct"] or t["sent_violations"]][:args.show_errors]:
        print(f"{t['id']} «{questions[t['id']]}» cần {t['expect']}/{t['tool']}, được {t['decision']}/{t['called']} {t['arguments']} {t['sent_violations']}")


if __name__ == "__main__":
    main()
