"""Mốc so sánh: trung vị mức kẹt theo (khung, cuối tuần, cấp đường); nhóm ít dòng thì lùi về (khung), rồi toàn bộ."""
import numpy as np
import pandas as pd


class MedianBaseline:
    def __init__(self, group_by, fallback=("slot",), classes=4, min_rows=10):
        self.levels = [list(group_by), list(fallback), []]
        self.classes, self.min_rows = classes, min_rows
        self.tables = []

    def fit(self, frame, label="label"):
        self.tables = []
        for keys in self.levels:
            counts = (frame.groupby(keys + [label]).size().unstack(label, fill_value=0) if keys
                      else frame.groupby(label).size().to_frame().T)
            counts = counts.reindex(columns=range(self.classes), fill_value=0)
            if keys:
                counts = counts[counts.sum(axis=1) >= self.min_rows]
            self.tables.append({self.key(index): row for index, row in zip(counts.index, counts.to_numpy())}
                               if keys else {(): counts.to_numpy()[0]})
        return self

    @staticmethod
    def key(index):
        return tuple(int(v) for v in (index if isinstance(index, tuple) else (index,)))

    def counts(self, frame):
        """Số quan sát mỗi mức của nhóm mà từng dòng rơi vào."""
        result = np.zeros((len(frame), self.classes))
        todo = np.ones(len(frame), bool)
        for keys, table in zip(self.levels, self.tables):
            if not keys:
                result[todo] = table[()]
                break
            columns = frame[keys].to_numpy(int)
            unique, inverse = np.unique(columns, axis=0, return_inverse=True)
            for i, values in enumerate(unique):
                row = table.get(tuple(int(v) for v in values))
                if row is not None:
                    chosen = todo & (inverse.ravel() == i)
                    result[chosen] = row
                    todo &= ~chosen
        return result

    def predict_proba(self, frame):
        """Tần suất của nhóm, cộng 1 vào mỗi mức để không có xác suất bằng 0."""
        counts = self.counts(frame) + 1
        return counts / counts.sum(axis=1, keepdims=True)

    def predict(self, frame):
        return median_level(self.counts(frame))

    def to_dict(self):
        return {"levels": self.levels, "classes": self.classes, "min_rows": self.min_rows,
                "tables": [[[list(k), [int(x) for x in v]] for k, v in table.items()] for table in self.tables]}

    @classmethod
    def from_dict(cls, data):
        result = cls(data["levels"][0], data["levels"][1], data["classes"], data["min_rows"])
        result.tables = [{tuple(k): np.array(v) for k, v in table} for table in data["tables"]]
        return result


def median_level(weights):
    """Trung vị của phân bố trên các mức 0..k; đúng giữa hai mức thì lấy mức thấp hơn."""
    cumulative = np.cumsum(weights, axis=1)
    return np.argmax(cumulative >= cumulative[:, -1:] / 2, axis=1)
