"""Chọn `basis` (dự báo dựa trên gì) và độ tin cậy. Chưa có số đo riêng D7b nên không bao giờ trả HIGH."""


def basis_of(slot, slots, *, model_ready, segment_count, inputs_complete):
    if not slots["first"] <= slot <= slots["last"]:
        return "NO_TRAINING_DATA"
    if not model_ready or not segment_count:
        return "BASELINE"
    return "MODEL" if inputs_complete else "MODEL_PARTIAL"


def confidence_of(basis, settings, *, observed_segments, coordinate_source, holiday):
    if basis == "NO_TRAINING_DATA":
        return None
    if basis != "MODEL" or holiday or observed_segments < settings["min_observed_segments"]:
        return "LOW"
    return "LOW" if coordinate_source in settings["approximate_coordinate_sources"] else "MEDIUM"
