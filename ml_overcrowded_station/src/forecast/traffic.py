"""M1: LightGBM 4 mức kẹt xe theo đoạn đường × khung 30 phút, kèm hiệu chỉnh xác suất và quy tắc ra mức."""
import json

import numpy as np
from scipy.optimize import minimize_scalar

from eval.metrics import confusion, congested, macro_f1

from . import features
from .baseline import MedianBaseline


def temperature_scale(probabilities, temperature):
    logits = np.log(np.clip(probabilities, 1e-12, 1)) / temperature
    logits -= logits.max(axis=1, keepdims=True)
    scaled = np.exp(logits)
    return scaled / scaled.sum(axis=1, keepdims=True)


def log_loss(probabilities, truth):
    return float(-np.log(np.clip(probabilities[np.arange(len(truth)), truth], 1e-12, 1)).mean())


def fit_temperature(probabilities, truth):
    result = minimize_scalar(lambda t: log_loss(temperature_scale(probabilities, t), truth),
                             bounds=(0.2, 5.0), method="bounded")
    return float(result.x)


def decide(probabilities, tau):
    """P(CONGESTED) + P(JAMMED) ≥ tau thì chọn mức cao hơn trong hai mức đó, ngược lại chọn trong FREE, SLOW."""
    return np.where(probabilities[:, 2:].sum(axis=1) >= tau,
                    2 + probabilities[:, 2:].argmax(axis=1), probabilities[:, :2].argmax(axis=1))


def choose_tau(probabilities, truth, settings):
    """Macro-F1 cao nhất trong các ngưỡng đạt recall; không ngưỡng nào đạt thì lấy macro-F1 cao nhất."""
    grid = np.arange(settings["tau_min"], settings["tau_max"] + 1e-9, settings["tau_step"])
    scored = []
    for tau in grid:
        table = confusion(truth, decide(probabilities, tau), 4)
        scored.append((congested(table)["recall"] >= settings["recall_min"], float(macro_f1(table)), round(float(tau), 2)))
    return max(scored)[2]


class TrafficModel:
    """Mô hình đã train cùng mọi thứ cần để dự báo lại y hệt: cột, nhiệt độ, ngưỡng, mốc trung vị."""

    def __init__(self, booster, columns, temperature, tau, baseline, meta=None):
        self.booster, self.columns = booster, list(columns)
        self.temperature, self.tau, self.baseline, self.meta = temperature, tau, baseline, meta or {}

    def predict_proba(self, frame, train):
        data = features.matrix(frame, train)
        if list(data.columns) != self.columns:
            raise features.ForbiddenFeature("Cột đầu vào khác lúc train")
        return temperature_scale(self.booster.predict(data.to_numpy()), self.temperature)

    def predict(self, frame, train):
        return decide(self.predict_proba(frame, train), self.tau)

    def save(self, folder):
        folder.mkdir(parents=True, exist_ok=True)
        self.booster.save_model(str(folder / "model.txt"))
        (folder / "model.json").write_text(json.dumps({
            "columns": self.columns, "temperature": self.temperature, "tau": self.tau,
            "baseline": self.baseline.to_dict(), "meta": self.meta}, ensure_ascii=False, indent=1), encoding="utf-8")

    @classmethod
    def load(cls, folder):
        import lightgbm

        data = json.loads((folder / "model.json").read_text(encoding="utf-8"))
        return cls(lightgbm.Booster(model_file=str(folder / "model.txt")), data["columns"], data["temperature"],
                   data["tau"], MedianBaseline.from_dict(data["baseline"]), data["meta"])


def train_booster(data, train, weights, overrides=None, validation=None, trees=None):
    """Có `validation` thì dừng sớm theo multi-logloss; không có thì train đúng `trees` cây."""
    import lightgbm

    settings = train["m1_traffic"]["model"]
    params = {**settings["params"], **(overrides or {}), "metric": "multi_logloss", "seed": train["seed"],
              "deterministic": True, "force_row_wise": True, "verbosity": -1}
    columns = features.names(train)
    categorical = train["m1_traffic"]["categorical"]

    def dataset(frame, weight=None, reference=None):
        return lightgbm.Dataset(features.matrix(frame, train).to_numpy(), frame["label"].to_numpy(), weight=weight,
                                feature_name=columns, categorical_feature=categorical, reference=reference,
                                free_raw_data=False)

    main = dataset(data, weights)
    if validation is None:
        return lightgbm.train(params, main, num_boost_round=trees)
    return lightgbm.train(params, main, num_boost_round=settings["max_trees"],
                          valid_sets=[dataset(validation, reference=main)],
                          callbacks=[lightgbm.early_stopping(settings["early_stopping_rounds"], verbose=False)])


def new_baseline(train):
    return MedianBaseline(["slot", "is_weekend", "street_level"], min_rows=train["m1_traffic"]["baseline"]["min_rows"])


def fit(data, validation, train, overrides=None):
    """Train, hiệu chỉnh và chọn ngưỡng. Nhiệt độ và ngưỡng chỉ nhìn tập validation."""
    from .dataset import day_weights

    weights = day_weights(data["day"], train["m1_traffic"]["day_weight_cap"])
    booster = train_booster(data, train, weights, overrides, validation)
    raw = booster.predict(features.matrix(validation, train).to_numpy(), num_iteration=booster.best_iteration)
    truth = validation["label"].to_numpy()
    temperature = fit_temperature(raw, truth)
    scaled = temperature_scale(raw, temperature)
    tau = choose_tau(scaled, truth, train["m1_traffic"]["decision"])
    return TrafficModel(booster, features.names(train), temperature, tau, new_baseline(train).fit(data),
                        {"trees": booster.best_iteration, "overrides": overrides or {},
                         "validation_log_loss": log_loss(scaled, truth)})
