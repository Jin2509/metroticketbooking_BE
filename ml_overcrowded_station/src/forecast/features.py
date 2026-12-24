"""Ghép các nhóm đặc trưng của M1 và chặn cột bị cấm (mã, tên, tọa độ thô...) ở cả lúc train lẫn lúc dự báo."""
import pandas as pd


class ForbiddenFeature(ValueError):
    """Cột định danh hoặc cột lạ lọt vào mô hình: điểm đánh giá sẽ cao giả và hỏng khi gặp ga mới."""


def names(train):
    return [name for group in train["m1_traffic"]["features"].values() for name in group]


def check_columns(columns, train):
    forbidden = sorted(set(columns) & set(train["forbidden_features"]))
    if forbidden:
        raise ForbiddenFeature(f"Đặc trưng bị cấm: {', '.join(forbidden)}")
    unknown = sorted(set(columns) - set(names(train)))
    if unknown:
        raise ForbiddenFeature(f"Đặc trưng chưa khai báo trong train.yaml: {', '.join(unknown)}")


def matrix(frame, train):
    """Ma trận đầu vào của mô hình, đúng thứ tự cột trong train.yaml. `street_type` thành mã số cố định."""
    columns = names(train)
    check_columns(columns, train)
    missing = [name for name in columns if name not in frame]
    if missing:
        raise ForbiddenFeature(f"Thiếu đặc trưng: {', '.join(missing)}")
    kinds = train["m1_traffic"]["street_types"] + ["other"]
    result = frame[columns].copy()
    result["street_type"] = pd.Series(result["street_type"], dtype=object).map({k: i for i, k in enumerate(kinds)})
    return result.astype(float)
