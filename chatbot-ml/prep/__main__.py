"""Chạy từ thư mục chatbot-ml: python -m prep <lệnh>"""
import argparse
import sys

from . import drafts, gazetteer, validate
from .common import PrepError, load_yaml


def main():
    parser = argparse.ArgumentParser(prog="python -m prep", description="Chuẩn bị dữ liệu cho chatbot")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("validate", help="kiểm tra cấu hình chatbot, không gọi mạng")
    commands.add_parser("gazetteer", help="D3: sinh tên gọi khác của ga và tuyến từ bản chụp quy hoạch")
    commands.add_parser("drafts", help="D0, D1, D5: sinh bản nháp để người rà lại; không ghi đè dòng người đã sửa")
    args = parser.parse_args()
    config = load_yaml("prep.yaml")
    try:
        match args.command:
            case "validate": validate.run(config)
            case "gazetteer": gazetteer.build(config)
            case "drafts": drafts.build(config)
    except PrepError as error:
        sys.exit(f"Lỗi: {error}")


if __name__ == "__main__":
    main()
