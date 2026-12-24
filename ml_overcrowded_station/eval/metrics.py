"""Thước đo: macro-F1, recall/precision nhóm kẹt, ECE và khoảng tin cậy bootstrap theo ngày."""
import numpy as np


def confusion(truth, predicted, classes):
    return np.bincount(np.asarray(truth) * classes + np.asarray(predicted), minlength=classes ** 2).reshape(classes, classes)


def macro_f1(matrix):
    """Nhận ma trận (..., k, k): dòng là nhãn thật, cột là dự báo. Mức không xuất hiện thì F1 = 0."""
    matrix = np.asarray(matrix, float)
    hit = np.diagonal(matrix, axis1=-2, axis2=-1)
    total = matrix.sum(-1) + matrix.sum(-2)
    return np.divide(2 * hit, total, out=np.zeros_like(hit), where=total > 0).mean(-1)


def congested(matrix, first=2):
    """Recall và precision khi gộp các mức từ `first` trở lên (Ùn ứ + Kẹt nặng)."""
    matrix = np.asarray(matrix, float)
    hit = matrix[first:, first:].sum()
    return {"recall": ratio(hit, matrix[first:].sum()), "precision": ratio(hit, matrix[:, first:].sum())}


def ratio(a, b):
    return float(a / b) if b else 0.0


def ece(probabilities, truth, predicted, bins=15):
    """Sai số hiệu chỉnh của lớp được dự báo: |tần suất đúng − xác suất| trung bình theo khoảng xác suất."""
    truth, predicted = np.asarray(truth), np.asarray(predicted)
    confidence = probabilities[np.arange(len(truth)), predicted]
    index = np.minimum((confidence * bins).astype(int), bins - 1)
    error = 0.0
    for b in range(bins):
        chosen = index == b
        if chosen.any():
            error += chosen.mean() * abs((truth[chosen] == predicted[chosen]).mean() - confidence[chosen].mean())
    return float(error)


def by_day(days, all_days, truth, predicted, classes):
    """Ma trận nhầm lẫn của từng ngày, để bootstrap theo ngày chỉ cần cộng lại."""
    position = np.searchsorted(all_days, np.asarray(days))
    flat = position * classes ** 2 + np.asarray(truth) * classes + np.asarray(predicted)
    return np.bincount(flat, minlength=len(all_days) * classes ** 2).reshape(len(all_days), classes, classes)


def paired_bootstrap(groups, rounds=1000, confidence=0.95, seed=42):
    """Khoảng tin cậy của (macro-F1 mô hình − macro-F1 mốc).

    `groups`: danh sách (days, truth, model, baseline, classes). Mỗi lần lặp lấy mẫu lại NGÀY một lần cho mọi nhóm,
    tính phần chênh từng nhóm rồi lấy trung bình cộng (T1 có một nhóm, T2 có bảy fold).
    """
    all_days = np.unique(np.concatenate([np.asarray(g[0]) for g in groups]))
    draws = np.random.default_rng(seed).multinomial(len(all_days), np.full(len(all_days), 1 / len(all_days)), rounds)
    samples, point = np.zeros(rounds), 0.0
    for days, truth, model, baseline, classes in groups:
        a, b = (by_day(days, all_days, truth, p, classes) for p in (model, baseline))
        point += (macro_f1(a.sum(0)) - macro_f1(b.sum(0))) / len(groups)
        samples += (macro_f1(np.tensordot(draws, a, 1)) - macro_f1(np.tensordot(draws, b, 1))) / len(groups)
    tail = (1 - confidence) / 2
    low, high = np.quantile(samples, [tail, 1 - tail])
    return {"difference": float(point), "low": float(low), "high": float(high), "days": len(all_days), "rounds": rounds}
