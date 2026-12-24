"""Client Gemini tối thiểu cho khung offline. Chỉ chạy khi người dùng tự đặt GEMINI_API_KEY trong môi trường."""
import json
import os
import urllib.error
import urllib.request

RETRYABLE = {408, 429, 500, 502, 503, 504}


class LlmError(Exception):
    """Mô hình không trả lời dùng được. Thông báo không chứa khoá API hay nội dung câu hỏi."""


class GeminiClient:
    def __init__(self, settings, model=None, api_key=None, base_url="https://generativelanguage.googleapis.com/v1beta", opener=None):
        self.settings = settings
        self.model = model or os.environ.get("GEMINI_MODEL", "gemini-3.8-flash")   # cùng mặc định với application.properties
        self.api_key = api_key or os.environ.get("GEMINI_API_KEY")
        self.base_url, self.opener = base_url, opener or urllib.request.urlopen
        if not self.api_key:
            raise LlmError("Thiếu GEMINI_API_KEY trong môi trường")

    def body(self, system, contents, declarations, mode):
        return {"systemInstruction": {"parts": [{"text": system}]}, "contents": contents,
                "tools": [{"functionDeclarations": declarations}], "toolConfig": {"functionCallingConfig": {"mode": mode}},
                "generationConfig": {"temperature": self.settings["temperature"], "maxOutputTokens": self.settings["max_output_tokens"]}}

    def generate(self, system, contents, declarations, mode, remaining):
        """Trả `content` của ứng viên đầu. `remaining()`: số giây còn lại của cả lượt; dưới 1 giây thì dừng."""
        request = urllib.request.Request(
            f"{self.base_url}/models/{self.model}:generateContent", method="POST",
            data=json.dumps(self.body(system, contents, declarations, mode)).encode(),
            headers={"Content-Type": "application/json", "x-goog-api-key": self.api_key})
        reason = "hết thời hạn"
        for _ in range(self.settings["max_attempts"]):
            if remaining() < 1:
                break
            try:
                with self.opener(request, timeout=min(self.settings["read_timeout_seconds"], remaining())) as response:
                    return self.content(json.load(response))
            except urllib.error.HTTPError as error:
                reason = f"HTTP {error.code}"
                if error.code not in RETRYABLE:
                    break
            except (urllib.error.URLError, TimeoutError, ValueError) as error:
                reason = type(error).__name__
        raise LlmError(f"Gọi Gemini thất bại: {reason}")

    @staticmethod
    def content(payload):
        candidate = (payload.get("candidates") or [{}])[0]
        if candidate.get("finishReason") == "MAX_TOKENS":
            raise LlmError("Câu trả lời bị cắt vì quá dài")
        if not candidate.get("content", {}).get("parts"):
            raise LlmError("Gemini không trả về nội dung")
        return candidate["content"]
