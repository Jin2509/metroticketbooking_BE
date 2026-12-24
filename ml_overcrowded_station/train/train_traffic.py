"""Train và đánh giá M1, kiểm định M2: python -m train.train_traffic --split t1|t2|final|all

`final` (và `all`) ghi models/<phiên bản>/ và eval/reports/<phiên bản>.json. Tập test chỉ dùng để chấm.
"""
import argparse
import hashlib
import json
import shutil
import sys
from datetime import datetime

import numpy as np

from crawl import stations
from crawl.common import ROOT, CrawlError, load_yaml, path, write_atomic
from eval.metrics import confusion, congested, ece, macro_f1, paired_bootstrap
from src.forecast import area, dataset, splits, traffic
from src.forecast.baseline import MedianBaseline
from src.forecast.location import LocationIndex


def load(train, crawl):
    observations = dataset.load_observations(train, crawl)
    # Vị trí chỉ phụ thuộc đoạn đường: tính một lần cho mỗi đoạn rồi ghép lại.
    unique = observations.drop_duplicates("segment_id")[["segment_id", "lat", "lon"]].reset_index(drop=True)
    located = LocationIndex.load(train, crawl).features(unique["lat"], unique["lon"])
    located.insert(0, "segment_id", unique["segment_id"])
    return observations.merge(located, on="segment_id", how="left", validate="many_to_one")


def score(truth, model_level, baseline_level):
    result = {"rows": len(truth)}
    for name, level in (("model", model_level), ("baseline", baseline_level)):
        table = confusion(truth, level, 4)
        result[name] = {"macro_f1": float(macro_f1(table)), **congested(table), "confusion": table.tolist()}
    return result


def evaluate_m1(model, test, train):
    truth = test["label"].to_numpy()
    probabilities = model.predict_proba(test, train)
    level, base = traffic.decide(probabilities, model.tau), model.baseline.predict(test)
    result = score(truth, level, base)
    result["ece"] = ece(probabilities, truth, level, train["acceptance"]["ece_bins"])
    result["log_loss"] = {"model": traffic.log_loss(probabilities, truth),
                          "baseline": traffic.log_loss(model.baseline.predict_proba(test), truth)}
    result.update(tau=model.tau, temperature=model.temperature, trees=model.meta["trees"])
    return result, probabilities, (test["day"].to_numpy(), truth, level, base, 4)


def evaluate_m2(cells, train_cells, probabilities, train):
    """`probabilities`: mảng theo chỉ số dòng quan sát (dòng ngoài tập test là NaN, không được dùng tới)."""
    baseline = MedianBaseline(["slot", "is_weekend"], classes=3, min_rows=train["m1_traffic"]["baseline"]["min_rows"]).fit(train_cells)
    truth, level = cells["label"].to_numpy(), area.predicted_cells(cells, probabilities, train)
    base = baseline.predict(cells)
    result = {"cells": len(cells), "days": int(cells["day"].nunique()), "labels": np.bincount(truth, minlength=3).tolist()}
    for name, predicted in (("model", level), ("baseline", base)):
        table = confusion(truth, predicted, 3)
        result[name] = {"macro_f1": float(macro_f1(table)), "confusion": table.tolist()}
    return result, (cells["day"].to_numpy(), truth, level, base, 3)


def spread(probabilities, mask, size):
    full = np.full((size, 4), np.nan)
    full[mask] = probabilities
    return full


def bootstrap(groups, train):
    settings = train["acceptance"]["bootstrap"]
    return paired_bootstrap(groups, settings["rounds"], settings["confidence"], train["seed"])


def search(data, validation, train):
    """Chọn tham số trên validation của T1. Không cấu hình nào nhìn thấy tập test."""
    trials = []
    for overrides in train["m1_traffic"]["search"]:
        model = traffic.fit(data, validation, train, overrides)
        table = confusion(validation["label"], model.predict(validation, train), 4)
        trials.append({"overrides": overrides, "log_loss": model.meta["validation_log_loss"], "trees": model.meta["trees"],
                       "macro_f1": float(macro_f1(table)), "recall": congested(table)["recall"], "tau": model.tau})
    return min(trials, key=lambda t: t["log_loss"])["overrides"], trials


def run_t1(observations, cells, train, overrides):
    a, b, c = splits.t1_time(observations, train)
    model = traffic.fit(observations[a], observations[b], train, overrides)
    m1, probabilities, group = evaluate_m1(model, observations[c], train)
    m1["bootstrap"] = bootstrap([group], train)
    days = observations["day"]
    test_cells = cells[cells["day"] > days[~c].max()]
    train_cells = cells[cells["day"] <= days[a].max()]
    m2, group = evaluate_m2(test_cells, train_cells, spread(probabilities, c, len(observations)), train)
    m2["bootstrap"] = bootstrap([group], train)
    return model, {"m1": m1, "m2": m2}


def run_t2(observations, cells, train, crawl, overrides):
    m1, m2, m1_groups, m2_groups, skipped = {}, {}, [], [], []
    groups = splits.fold_stations(crawl)
    for fold, a, b, c in splits.t2_area(observations, train, crawl):
        model = traffic.fit(observations[a], observations[b], train, overrides)
        m1[fold], probabilities, group = evaluate_m1(model, observations[c], train)
        m1_groups.append(group)
        codes = {s["code"] for s in groups[fold]}
        test_cells = cells[cells["station"].isin(codes)]
        if len(test_cells) < train["m2_area"]["min_cells_per_fold"]:
            skipped.append({"fold": fold, "cells": len(test_cells)})
            continue
        # Mốc của M2 chỉ học từ ô không chứa đoạn nào thuộc vùng test.
        inside = np.flatnonzero(c)
        train_cells = cells[[not np.isin(rows, inside).any() for rows in cells["rows"]]]
        m2[fold], group = evaluate_m2(test_cells, train_cells, spread(probabilities, c, len(observations)), train)
        m2_groups.append(group)

    def mean(folds, *keys):
        values = []
        for item in folds.values():
            for key in keys:
                item = item[key]
            values.append(item)
        return float(np.mean(values))

    def pair(folds, *keys):
        return {name: mean(folds, name, *keys) for name in ("model", "baseline")}

    return {
        "m1": {"folds": m1, "macro_f1": pair(m1, "macro_f1"), "recall": pair(m1, "recall"), "precision": pair(m1, "precision"),
               "ece": mean(m1, "ece"), "bootstrap": bootstrap(m1_groups, train)},
        "m2": {"folds": m2, "skipped": skipped, "macro_f1": pair(m2, "macro_f1"), "bootstrap": bootstrap(m2_groups, train)}}


def judge(report, train):
    """C1–C4 của spec A mục 7. C5 do run_daily kiểm tra."""
    rules, t1, t2 = train["acceptance"], report["t1"], report["t2"]
    checks = {
        "C1": t1["m1"]["bootstrap"]["low"] > 0 and t2["m1"]["bootstrap"]["low"] > 0,
        "C2": t2["m1"]["recall"]["model"] >= rules["congested_recall_min"],
        "C3": t1["m1"]["ece"] <= rules["ece_max"],
        "C4": t1["m2"]["bootstrap"]["low"] > 0 and t2["m2"]["bootstrap"]["low"] > 0}
    m1 = checks["C1"] and checks["C2"] and checks["C3"]
    return checks, {"m1": "M1_PASS" if m1 else "M1_BASELINE", "m2": "M2_PASS" if m1 and checks["C4"] else "M2_EXPERIMENTAL"}


def fit_final(observations, chosen, train):
    """Train lại trên T1 train + validation với số cây, nhiệt độ và ngưỡng đã chọn; tập test vẫn để riêng."""
    a, b, _ = splits.t1_time(observations, train)
    data = observations[a | b]
    weights = dataset.day_weights(data["day"], train["m1_traffic"]["day_weight_cap"])
    booster = traffic.train_booster(data, train, weights, chosen.meta["overrides"], trees=chosen.meta["trees"])
    return traffic.TrafficModel(booster, chosen.columns, chosen.temperature, chosen.tau, traffic.new_baseline(train).fit(data),
                                dict(chosen.meta))


def version_of(model, train):
    text = model.booster.model_to_string() + json.dumps(train, sort_keys=True, default=str)
    return f"m1-{datetime.now():%Y%m%d}-{hashlib.sha256(text.encode()).hexdigest()[:7]}"


def main():
    parser = argparse.ArgumentParser(prog="python -m train.train_traffic")
    parser.add_argument("--split", choices=["t1", "t2", "final", "all"], default="all")
    split = parser.parse_args().split
    train, crawl = load_yaml("train.yaml"), load_yaml("crawl.yaml")
    try:
        observations = load(train, crawl)
        cells = area.observed_cells(observations, stations.load(crawl), train)
        a, b, _ = splits.t1_time(observations, train)
        overrides, trials = search(observations[a], observations[b], train)
        report = {"rows": len(observations), "m2_cells": len(cells), "search": trials, "chosen": overrides}
        chosen, report["t1"] = run_t1(observations, cells, train, overrides)
        if split != "t1":
            report["t2"] = run_t2(observations, cells, train, crawl, overrides)
            report["checks"], report["conclusion"] = judge(report, train)
        if split in ("t1", "t2"):
            print(json.dumps(report[split], ensure_ascii=False, indent=1))
            return
        save(fit_final(observations, chosen, train), report, train)
    except CrawlError as error:
        sys.exit(f"Lỗi: {error}")


def save(model, report, train):
    version = version_of(model, train)
    gain = dict(zip(model.columns, model.booster.feature_importance("gain").tolist()))
    total = sum(gain.values()) or 1
    report["importance"] = {k: round(v / total, 4) for k, v in sorted(gain.items(), key=lambda kv: -kv[1])}
    settings = train["m1_traffic"]
    report = {"model_version": version, "trained_at": datetime.now().astimezone().isoformat(timespec="seconds"),
              "data_sha256": dataset.data_fingerprint([settings["data"], settings["segments"], settings["nodes"]]), **report}
    model.meta.update(version=version, conclusion=report["conclusion"], data_sha256=report["data_sha256"])
    folder = path(train["output"]["models"]) / version
    model.save(folder)
    shutil.copy(ROOT / "configs" / "train.yaml", folder / "train.yaml")
    write_atomic(path(train["output"]["models"]) / "latest.txt", version + "\n")
    target = path(train["output"]["reports"]) / f"{version}.json"
    write_atomic(target, json.dumps(report, ensure_ascii=False, indent=1) + "\n")
    print(json.dumps({"version": version, "checks": report["checks"], **report["conclusion"]}, ensure_ascii=False))
    print(f"Báo cáo: {target.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
