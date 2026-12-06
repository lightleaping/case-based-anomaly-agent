from __future__ import annotations

import argparse
import csv
import json
from pathlib import Path

import numpy as np
from sklearn.metrics import precision_recall_curve


COLORS = {"isolation_forest": "#2563eb", "autoencoder": "#d97706"}


def _read_scores(path: Path) -> list[dict[str, str]]:
    with path.open(encoding="utf-8", newline="") as source:
        return list(csv.DictReader(source))


def _pr_svg(rows: list[dict[str, str]], title: str) -> str:
    width, height, left, top, plot_w, plot_h = 900, 520, 90, 55, 740, 370
    parts = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}">',
             '<rect width="100%" height="100%" fill="white"/>', f'<text x="450" y="30" text-anchor="middle" font-family="Arial" font-size="22" font-weight="700">{title}</text>']
    for tick in range(6):
        value = tick / 5; x = left + value * plot_w; y = top + plot_h - value * plot_h
        parts += [f'<line x1="{x}" y1="{top}" x2="{x}" y2="{top+plot_h}" stroke="#e5e7eb"/>',
                  f'<line x1="{left}" y1="{y}" x2="{left+plot_w}" y2="{y}" stroke="#e5e7eb"/>',
                  f'<text x="{x}" y="{top+plot_h+25}" text-anchor="middle" font-family="Arial" font-size="13">{value:.1f}</text>',
                  f'<text x="{left-12}" y="{y+5}" text-anchor="end" font-family="Arial" font-size="13">{value:.1f}</text>']
    labels = np.asarray([int(row["label"]) for row in rows])
    for offset, model in enumerate(("isolation_forest", "autoencoder")):
        scores = np.asarray([float(row[f'{model.replace("_forest", "")}_score']) for row in rows])
        precision, recall, _ = precision_recall_curve(labels, scores)
        points = " ".join(f"{left + r*plot_w:.1f},{top + plot_h - p*plot_h:.1f}" for r, p in zip(recall, precision, strict=True))
        parts.append(f'<polyline points="{points}" fill="none" stroke="{COLORS[model]}" stroke-width="3"/>')
        parts.append(f'<rect x="{left+470}" y="{top+18+offset*28}" width="18" height="4" fill="{COLORS[model]}"/><text x="{left+498}" y="{top+25+offset*28}" font-family="Arial" font-size="14">{model}</text>')
    parts += [f'<text x="{left+plot_w/2}" y="{height-25}" text-anchor="middle" font-family="Arial" font-size="15">Recall</text>',
              f'<text x="22" y="{top+plot_h/2}" transform="rotate(-90 22 {top+plot_h/2})" text-anchor="middle" font-family="Arial" font-size="15">Precision</text>', '</svg>']
    return "".join(parts)


def _case(rows: list[dict[str, str]], predicate) -> dict | None:
    for row in rows:
        rule = row["rule"] == "1"; iso = float(row["isolation_score"]) >= float(row["isolation_threshold"])
        ae = float(row["autoencoder_score"]) >= float(row["autoencoder_threshold"]); label = row["label"] == "1"
        if predicate(label, rule, iso, ae):
            return {key: row[key] for key in row}
    return None


def generate(internal: Path, gaia: Path, output: Path) -> dict:
    output.mkdir(parents=True, exist_ok=True)
    internal_result = json.loads((internal / "results.json").read_text(encoding="utf-8"))
    gaia_result = json.loads((gaia / "evaluation.json").read_text(encoding="utf-8"))
    internal_scores, gaia_scores = _read_scores(internal / "test_scores.csv"), _read_scores(gaia / "test_scores.csv")
    with (output / "model_comparison.csv").open("w", encoding="utf-8", newline="") as target:
        writer = csv.DictWriter(target, fieldnames=["dataset", "detector", "precision", "recall", "f1", "false_positive_rate", "tp", "fp", "tn", "fn"]); writer.writeheader()
        for dataset, comparison in (("internal", internal_result["test_comparison"]), ("gaia", gaia_result["comparison"])):
            for detector, values in comparison.items():
                writer.writerow({"dataset": dataset, "detector": detector, "precision": values["precision"], "recall": values["recall"], "f1": values["f1"],
                                 "false_positive_rate": values["false_positive_rate"], "tp": values["true_positive"], "fp": values["false_positive"], "tn": values["true_negative"], "fn": values["false_negative"]})
    (output / "internal_pr_curve.svg").write_text(_pr_svg(internal_scores, "Internal synthetic test precision recall"), encoding="utf-8")
    (output / "gaia_pr_curve.svg").write_text(_pr_svg(gaia_scores, "GAIA subset test precision recall"), encoding="utf-8")
    cases = {
        "common_detection": _case(internal_scores, lambda label, rule, iso, ae: label and rule and (iso or ae)),
        "ai_only_detection": _case(internal_scores, lambda label, rule, iso, ae: label and not rule and (iso or ae)),
        "rule_only_detection": _case(internal_scores, lambda label, rule, iso, ae: label and rule and not (iso or ae)),
        "missed_anomaly": _case(gaia_scores, lambda label, rule, iso, ae: label and not rule and not iso and not ae),
        "false_positive": _case(gaia_scores, lambda label, rule, iso, ae: not label and (iso or ae)),
    }
    (output / "representative_cases.json").write_text(json.dumps(cases, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    summary = {
        "internal": internal_result["test_comparison"], "gaia": gaia_result["comparison"],
        "internal_fault_detection": internal_result["fault_detection"], "gaia_category_detection": gaia_result["category_detection"],
        "representative_cases": cases,
        "commands": [
            "python -m logguard_ai.internal_experiment --output artifacts/experiments/internal-v1 --seed 42 --epochs 80",
            "python -m logguard_ai.gaia_adapter --source external/gaia/raw/metric_detection/metric_detection --source-zip external/gaia/raw/metric_detection.zip --output artifacts/experiments/gaia-v1 --epochs 40",
            "python -m logguard_ai.reporting --internal artifacts/experiments/internal-v1 --gaia artifacts/experiments/gaia-v1 --output artifacts/final-report",
        ],
    }
    (output / "results_summary.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False, sort_keys=True) + "\n", encoding="utf-8")
    return summary


def main() -> None:
    parser = argparse.ArgumentParser(); parser.add_argument("--internal", type=Path, required=True); parser.add_argument("--gaia", type=Path, required=True); parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(); print(json.dumps(generate(args.internal, args.gaia, args.output), indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
