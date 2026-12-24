"""Thử khung chatbot offline: python -m src.chat "vé từ Bến Thành đi Thủ Đức bao nhiêu tiền" (thêm --gemini để gọi mô hình thật)."""
import argparse

from .dialog.pipeline import Chatbot, load_yaml
from .llm.gemini import GeminiClient, LlmError


def main():
    parser = argparse.ArgumentParser(prog="python -m src.chat")
    parser.add_argument("question", nargs="*", help="bỏ trống để hỏi nhiều câu liên tiếp")
    parser.add_argument("--gemini", action="store_true", help="dùng Gemini thật, cần GEMINI_API_KEY trong môi trường")
    args = parser.parse_args()
    try:
        bot = Chatbot(llm=GeminiClient(load_yaml("serve.yaml")["chatbot"]) if args.gemini else None)
    except LlmError as error:
        parser.exit(1, f"Lỗi: {error}\n")
    print("(Dữ liệu giá vé, giờ tàu ở đây là dữ liệu cố định để thử, không phải số thật.)")
    questions = [" ".join(args.question)] if args.question else iter(lambda: input("\nBạn: ").strip(), "")
    for question in questions:
        turn = bot.ask(question, user_id="demo")
        print(f"{turn.answer}\n  [{turn.outcome} · {turn.result} · {', '.join(name for name, *_ in turn.calls) or 'không gọi hàm'}]")


if __name__ == "__main__":
    try:
        main()
    except (EOFError, KeyboardInterrupt):
        print()
