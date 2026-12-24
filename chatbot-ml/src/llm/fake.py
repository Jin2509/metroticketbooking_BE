"""Mô hình giả cho test: phát lại các lượt đã soạn sẵn và ghi lại request nhận được."""
from .gemini import LlmError


def call(name, **arguments):
    return {"role": "model", "parts": [{"functionCall": {"name": name, "args": arguments}}]}


def say(text):
    return {"role": "model", "parts": [{"text": text}]}


class FakeLlm:
    def __init__(self, *turns):
        self.turns, self.requests = list(turns), []

    def generate(self, system, contents, declarations, mode, remaining):
        self.requests.append({"system": system, "contents": list(contents), "mode": mode, "tools": [d["name"] for d in declarations]})
        if not self.turns:
            raise LlmError("Hết kịch bản")
        turn = self.turns.pop(0)
        if isinstance(turn, Exception):
            raise turn
        return turn
