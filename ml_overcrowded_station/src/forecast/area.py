"""Gộp xác suất theo đoạn về một vùng 2 km: M1 của ga (trục dẫn vào nặng nhất) và M2 (tỷ lệ đường ùn ứ)."""
import numpy as np
import pandas as pd

from .dataset import haversine

AREA_LEVELS = ["LOW", "MEDIUM", "HIGH"]


def area_segments(segments, lat, lon, settings):
    """Các đoạn có trung điểm trong bán kính, kèm trọng số M1 (`w`: chiều dài × cấp × vòng) và M2 (`w_area`: bỏ vòng)."""
    # Lọc nhanh theo khung vuông trước khi tính haversine cho hàng chục nghìn đoạn.
    margin = settings["radius_m"] / 100_000
    box = ((segments["lat"] - lat).abs() <= margin) & ((segments["lon"] - lon).abs() <= margin)
    found = segments.loc[box, ["lat", "lon", "length", "street_level", "street_name"]]
    distance = haversine(found["lat"].to_numpy(), found["lon"].to_numpy(), lat, lon)
    found = found.assign(distance=distance)[distance <= settings["radius_m"]]
    found["w_area"] = found["length"] * found["street_level"].map(settings["level_weight"])
    ring = np.where(found["distance"] <= settings["inner_m"], settings["ring_weight"]["inner"], settings["ring_weight"]["outer"])
    found["w"] = found["w_area"] * ring
    return found


def axes(found, settings):
    """Trục dẫn vào ga: đường có tên, đủ cấp, đủ dài trong vùng và chạm vòng trong."""
    rule = settings["axis"]
    named = found[found["street_name"].notna() & (found["street_name"].astype(str).str.strip() != "")]
    result = {}
    for name, group in named.groupby("street_name"):
        main = group[group["street_level"] <= rule["max_street_level"]]
        if main["length"].sum() >= rule["min_length_m"] and (main["distance"] <= settings["inner_m"]).any():
            result[name] = main.index
    return result


class AreaPlan:
    """Trọng số gộp của một tọa độ, tính một lần rồi dùng cho mọi khung giờ.

    `probabilities` truyền vào các hàm là mảng (số đoạn trong vùng × 4), cùng thứ tự với `index`.
    """

    def __init__(self, segments, lat, lon, settings):
        found = area_segments(segments, lat, lon, settings)
        self.index = found.index.to_numpy()
        self.max_names = settings["axis"]["max_names"]
        self.names, rows = [], []
        position = pd.Series(range(len(found)), index=found.index)
        for name, members in axes(found, settings).items():
            row = np.zeros(len(found))
            row[position.loc[members]] = found.loc[members, "w"]
            if row.sum() > 0:
                self.names.append(name)
                rows.append(row / row.sum())
        if not rows and found["w"].sum() > 0:          # không có trục nào: trung bình mọi đoạn, không nêu tên đường
            rows.append((found["w"] / found["w"].sum()).to_numpy())
        self.axis_weights = np.array(rows).reshape(len(rows), len(found))
        total = found["w_area"].sum()
        self.area_weights = (found["w_area"] / total).to_numpy() if total > 0 else np.zeros(len(found))

    @property
    def empty(self):
        return not len(self.axis_weights)

    def traffic(self, probabilities):
        """Xác suất 4 mức của trục nặng nhất và tên tối đa 3 trục nặng nhất."""
        scored = self.axis_weights @ probabilities
        order = sorted(range(len(scored)), key=lambda i: (-scored[i, 2:].sum(), self.names[i] if self.names else ""))
        return scored[order[0]], [self.names[i] for i in order[:self.max_names]] if self.names else []

    def share(self, probabilities):
        """M2: tỷ lệ (có trọng số) đường đang ùn ứ hoặc kẹt nặng."""
        return float(self.area_weights @ probabilities[:, 2:].sum(axis=1))


def congested_share(probabilities, weights):
    return float(np.average(np.asarray(probabilities)[:, 2:].sum(axis=1), weights=weights))


def area_level(share, settings):
    return AREA_LEVELS[int(share >= settings["share_medium"]) + int(share > settings["share_high"])]


def observed_cells(observations, station_list, train):
    """Ô (ga × khung 30 phút của một ngày) có đủ đoạn được đo. Cho tỷ lệ thật và danh sách dòng để tính tỷ lệ dự báo."""
    settings, minimum = train["aggregation"], train["m2_area"]["min_segments_per_cell"]
    cells = []
    for s in station_list:
        inside = haversine(observations["lat"].to_numpy(), observations["lon"].to_numpy(), s["lat"], s["lon"]) <= settings["radius_m"]
        near = observations[inside]
        weight = near["length"] * near["street_level"].map(settings["level_weight"])
        for time, group in near.groupby("time"):
            if group["segment_id"].nunique() < minimum:
                continue
            w = weight.loc[group.index]
            cells.append({"station": s["code"], "time": time, "day": time.normalize(), "slot": int(group["slot"].iloc[0]),
                          "is_weekend": int(group["is_weekend"].iloc[0]), "rows": group.index.to_numpy(), "weights": w.to_numpy(),
                          "share": float(np.average(group["label"] >= 2, weights=w))})
    frame = pd.DataFrame(cells)
    frame["label"] = [AREA_LEVELS.index(area_level(s, train["m2_area"])) for s in frame["share"]]
    return frame


def predicted_cells(cells, probabilities, train):
    """Mức M2 dự báo trên ĐÚNG các đoạn được quan sát của ô. `probabilities`: mảng theo chỉ số dòng quan sát."""
    return np.array([AREA_LEVELS.index(area_level(congested_share(probabilities[rows], weights), train["m2_area"]))
                     for rows, weights in zip(cells["rows"], cells["weights"])], dtype=int)
