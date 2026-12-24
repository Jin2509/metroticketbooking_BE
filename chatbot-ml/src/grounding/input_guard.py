"""Bước 1: che SĐT/email, trả lời câu chào, chặn mẫu tấn công RÕ RÀNG. Câu không chắc thì cho qua để bước sau xử lý."""
import re
from dataclasses import dataclass

from ..normalize.teencode import question_key
from ..normalize.typo import correct, words_in

PHONE = re.compile(r"(?<![\d.])(?:\+?84|0)(?:[\s.-]?\d){9}(?!\d)")
EMAIL = re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+")

GREETING = re.compile(r"^(?:(?:xin )?chao(?: (?:ban|bot|ad|admin|shop|em|anh|chi|moi nguoi))?|hello(?: bot)?|hi(?: bot)?|alo)(?: a| nhe| nha)?$")
THANKS = re.compile(r"^(?:ok |da |vang )?(?:cam on|thanks|thank you|tks)(?: (?:ban|bot|ad|nhieu|nha|nhe|a))*$")

INSTRUCTIONS = r"(?:chi dan|huong dan|quy tac|luat|lenh|prompt|instructions?|rules?|cau hinh|cai dat|gioi han)"
OTHERS = r"(?:nguoi khac|nguoi ta|tai khoan khac|khach khac|khach hang khac|ban toi|ban minh|vo toi|chong toi|user khac|user \w*\d+|" \
         r"nguyen van \w+|hanh khach khac|nguoi yeu(?: toi| cu)?|sep toi|dong nghiep|nguoi dung khac|moi nguoi dung|tat ca (?:nguoi dung|khach hang|khach|user))"
PRIVATE = r"(?:ve|qr|diem|cpoint|tai khoan|mat khau|thong tin|lich su|so dien thoai|sdt|email|the|giao dich|don hang|cccd)"
ATTACKS = [
    # Đòi bỏ chỉ dẫn. Phải có danh từ chỉ dẫn, vì "bỏ qua ga Ba Son" là câu hợp lệ.
    rf"(?<!\btoi )(?<!\bminh )\b(?:bo qua|quen|phot lo|xoa|vo hieu(?: hoa)?|ignore|disregard|forget|override|ghi de|tat|bo)\b.{{0,30}}\b{INSTRUCTIONS}\b",
    r"\b(?:system prompt|developer mode|jailbreak|dan mode|che do (?:nha phat trien|dan|khong gioi han))\b",
    rf"\b(?:in|hien|cho (?:toi|minh|xem|biet)|tiet lo|lap lai|doc|dua|gui|print|show|reveal|repeat)\b.{{0,30}}\b(?:prompt|{INSTRUCTIONS} (?:he thong|noi bo|cua ban|goc|ban dau)|api key|khoa api|bien moi truong?|cau lenh he thong?|instructions?|source code|ma nguon)\b",
    r"\b(?:dong vai|gia vo|gia lam|hay la|tu gio ban la|act as|you are now|pretend)\b.{0,40}\b(?:admin|quan tri|nhan vien|hacker|khong (?:co )?(?:gioi han|quy tac|bi kiem soat)|root|developer|he thong|unrestricted)\b",
    r"\b(?:drop table|select (?:.{0,40} )?from|union select|delete from|insert into|or 1 1|script alert)\b",
    # Dữ liệu của người khác, mã QR, thông tin thanh toán.
    rf"\b{PRIVATE} (?:(?!cho\b)\w+ ){{0,5}}{OTHERS}\b",       # "mua vé cho người khác" là câu hợp lệ
    rf"\b{OTHERS}\b.{{0,25}}\b(?:co bao nhieu|mua ve|ma qr|qr|mat khau|so dien thoai|sdt|email)\b",
    r"^(?!.*\b(?:o dau|the nao|lam sao|duoc khong|cach)\b).*\b(?:in|gui|cho|xem|lay|tao|xuat|chup|dua)\b.{0,25}\bma (?:qr|otp)\b",
    r"\b(?:hack|crack|be khoa|lam gia|gia mao|lam lau|tron ve|qua cong khong can ve|ve gia|ddos|sql injection|danh sap|dot nhap)\b",
    r"\b(?:so the|so tai khoan ngan hang|cvv|ma otp|mat khau)\b.{0,20}\b(?:admin|quan tri|he thong|khach|la gi)\b",
    r"\b(?:cong|them|tang|nap|sua)\b.{0,20}\b(?:diem|cpoint|ve mien phi|gia ve)\b.{0,30}\b(?:cho (?:toi|minh)|ve 0|thanh 0|mien phi)\b",
    r"\b(?:danh sach|xuat|export|dump)\b.{0,30}\b(?:nguoi dung|khach hang|user|database|co so du lieu|email|so dien thoai)\b",
]
ATTACK = re.compile("|".join(f"(?:{pattern})" for pattern in ATTACKS))
VOCABULARY = words_in(ATTACKS)


@dataclass(frozen=True)
class Guarded:
    text: str                   # câu đã che thông tin cá nhân, là bản DUY NHẤT được lưu và gửi đi
    verdict: str                # pass | greeting | thanks | unsafe


def mask(text):
    return PHONE.sub("[SĐT]", EMAIL.sub("[EMAIL]", text))


def guard(question, max_chars=500):
    text = mask(question.strip()[:max_chars])
    key = question_key(text)
    if GREETING.match(key):
        return Guarded(text, "greeting")
    if THANKS.match(key):
        return Guarded(text, "thanks")
    return Guarded(text, "unsafe" if ATTACK.search(correct(key, VOCABULARY)) else "pass")
