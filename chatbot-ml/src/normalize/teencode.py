"""Mở rộng viết tắt địa danh và teencode; bản Python của `ChatText.placeKey` / `ChatText.questionKey`.

Hai bên phải giống nhau: `eval/golden/lookup_D3.jsonl` là bộ ca chung. Sửa ở đây thì đề xuất sửa cả `ChatText.java`.
"""
import re

from .diacritics import fold

PLACES = {
    "bx": "ben xe", "dh": "dai hoc", "dhqg": "dai hoc quoc gia", "bv": "benh vien", "cv": "cong vien", "sb": "san bay",
    "tsn": "tan son nhat", "cnc": "cong nghe cao", "kcnc": "khu cong nghe cao", "shtp": "khu cong nghe cao",
    "kdt": "khu do thi", "kdl": "khu du lich", "tp": "thanh pho", "tphcm": "thanh pho ho chi minh", "hcm": "ho chi minh",
    "sg": "sai gon", "ntp": "nha hat thanh pho", "vx": "vong xoay", "cho bt": "cho ben thanh"}
CHAT = {
    "ko": "khong", "k": "khong", "kh": "khong", "hok": "khong", "khg": "khong", "dc": "duoc", "j": "gi", "bn": "bao nhieu",
    "bnhieu": "bao nhieu", "ntn": "nhu the nao", "mk": "minh", "mik": "minh", "tg": "thoi gian", "sv": "sinh vien",
    "hs": "hoc sinh", "trc": "truoc", "vs": "voi", "cx": "cung", "lm": "lam", "mn": "moi nguoi", "ae": "anh em", "ib": "nhan tin"}
DIGITS = ["khong", "mot", "hai", "ba", "tu", "nam", "sau", "bay", "tam", "chin"]


def expand(folded, dictionary):
    padded = f" {folded} "
    for key in sorted(dictionary, key=len, reverse=True):
        for _ in range(2):                      # hai lần để bắt các từ liền kề nhau ("ko ko")
            padded = padded.replace(f" {key} ", f" {dictionary[key]} ")
    return re.sub(r"\s+", " ", padded).strip()


def place_key(text):
    folded = re.sub(r"\bq\s*(\d{1,2})\b", r"quan \1", fold(text))
    folded = re.sub(r"\bnga (\d)\b", lambda m: "nga " + DIGITS[int(m[1])], folded)
    return expand(folded, PLACES)


def question_key(text):
    folded = re.sub(r"\b(tuyen|line|metro|so)(\d)", r"\1 \2", fold(text))
    folded = re.sub(r"\bq\s*(\d{1,2})\b", r"quan \1", folded)
    return expand(expand(folded, CHAT), PLACES)
