#!/usr/bin/env python3
"""Analyse another meal-prep app's recipe export without loading it into memory.

Reads <export>/recipes.json as a stream (truncation tolerant) and writes
private, per-user outputs to --out (default: data/private/app-export/):

  ingredient_names.csv      name, occurrences, units, quantity stats per unit
  diet_variant_groups.json  same-title groups and their ingredient diffs
  nutrition_stats.csv       per-recipe batch kcal, Atwater ratios, variants, image
  summary.json              aggregate counts only (safe to quote in reports)

Everything except summary.json contains data derived from the export and must
never be committed. Usage:

  python tools/export-analyze/analyze.py <path-to-export-dir> [--out DIR]
"""
from __future__ import annotations

import argparse
import csv
import json
import os
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path

NUTRIENT_KEYS = ("calories", "protein_g", "fat_g", "net_carbs_g",
                 "total_carbs_g", "fiber_g", "sodium_mg", "sugar_g")
EXPECTED_KEYS = {"id", "title", "intro", "prep_time_minutes", "servings",
                 "is_freezable", "is_meal_preppable", "image", "nutrition_batch",
                 "nutrition_per_serving", "macro_variants", "ingredients", "steps"}


def stream_records(path: Path, chunk_size: int = 1 << 20):
    """Yield top-level array elements one at a time.

    Uses raw_decode over a sliding buffer, so a record cut off mid-way at EOF
    is reported via the returned stats instead of raising.
    """
    decoder = json.JSONDecoder()
    stats = {"truncated_tail_bytes": 0}
    buf = ""
    pos = 0
    eof = False
    started = False
    with open(path, encoding="utf-8") as f:
        while True:
            # Skip separators.
            while True:
                while pos < len(buf) and buf[pos] in " \t\r\n,":
                    pos += 1
                if pos < len(buf) or eof:
                    break
                buf, pos = buf[pos:] + f.read(chunk_size), 0
                eof = eof or len(buf) == 0
            if not started:
                if pos < len(buf) and buf[pos] == "[":
                    pos += 1
                    started = True
                    continue
                if pos >= len(buf):
                    break
                raise ValueError("recipes.json does not start with an array")
            if pos >= len(buf) or buf[pos] == "]":
                break
            try:
                obj, end = decoder.raw_decode(buf, pos)
            except json.JSONDecodeError:
                if eof:
                    stats["truncated_tail_bytes"] = len(buf) - pos
                    break
                more = f.read(chunk_size)
                if not more:
                    eof = True
                buf, pos = buf[pos:] + more, 0
                continue
            pos = end
            yield obj
            if pos > chunk_size:
                buf, pos = buf[pos:], 0
    stream_records.last_stats = stats


def norm_name(s: str) -> str:
    return " ".join(s.split()).casefold()


def pct(n: int, d: int) -> float:
    return round(100.0 * n / d, 2) if d else 0.0


def atwater(n: dict, carbs_key: str):
    try:
        kcal = n["calories"]
        if not kcal:
            return None
        return (n["protein_g"] * 4 + n[carbs_key] * 4 + n["fat_g"] * 9) / kcal
    except (KeyError, TypeError):
        return None


def ing_key(i: dict) -> str:
    return norm_name(i.get("ingredient") or "")


def ing_label(i: dict) -> str:
    q = i.get("quantity")
    u = i.get("unit") or ""
    q = "" if q is None else f"{q:g}"
    return f"{i.get('ingredient')} [{q}{u}]".strip()


def describe_type(v) -> str:
    return "null" if v is None else type(v).__name__


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("export_dir", type=Path)
    ap.add_argument("--out", type=Path, default=Path("data/private/app-export"))
    args = ap.parse_args(argv)

    recipes_path = args.export_dir / "recipes.json"
    images_dir = args.export_dir / "images"
    image_ids = set()
    if images_dir.is_dir():
        for name in os.listdir(images_dir):
            stem = name.rsplit(".", 1)[0]
            if stem.startswith("recipe_") and stem[7:].isdigit():
                image_ids.add(int(stem[7:]))
    args.out.mkdir(parents=True, exist_ok=True)

    # Per-name accumulators, keyed by normalised name.
    name_display = defaultdict(Counter)
    name_count = Counter()
    name_qty = defaultdict(lambda: defaultdict(list))
    name_unit_rows = defaultdict(Counter)
    unit_count = Counter()
    by_title = defaultdict(list)
    nutrition_rows = []

    shape = {
        "missing_keys": Counter(), "extra_keys": Counter(),
        "field_types": defaultdict(Counter), "servings_values": Counter(),
        "batch_equals_per_serving": 0, "image_path_sep": Counter(),
        "image_ext": Counter(), "image_ref_missing_file": 0,
        "placeholder_nutrition": 0, "zero_kcal": 0, "empty_ingredients": 0,
        "empty_steps": 0, "ingredient_quantity_types": Counter(),
        "ingredient_unit_null_with_qty": 0, "ingredient_qty_null_with_unit": 0,
        "duplicate_ids": 0, "variant_kcal_differs_from_batch": 0,
        "variant_names": Counter(), "prep_null": 0,
        "ingredient_extra_keys": Counter(),
    }
    seen_ids = set()
    total_rows = 0
    ingredient_ids = set()

    for r in stream_records(recipes_path):
        keys = set(r)
        for k in EXPECTED_KEYS - keys:
            shape["missing_keys"][k] += 1
        for k in keys - EXPECTED_KEYS:
            shape["extra_keys"][k] += 1
        for k, v in r.items():
            shape["field_types"][k][describe_type(v)] += 1
        rid = r.get("id")
        if rid in seen_ids:
            shape["duplicate_ids"] += 1
        seen_ids.add(rid)
        shape["servings_values"][str(r.get("servings"))] += 1
        nb = r.get("nutrition_batch") or {}
        ns = r.get("nutrition_per_serving") or {}
        if nb == ns:
            shape["batch_equals_per_serving"] += 1
        vals = [nb.get(k) for k in NUTRIENT_KEYS]
        if vals and all(v is not None for v in vals) and len(set(vals)) == 1:
            shape["placeholder_nutrition"] += 1
        if not nb.get("calories"):
            shape["zero_kcal"] += 1

        img = r.get("image") or ""
        if "\\" in img:
            shape["image_path_sep"]["backslash"] += 1
        elif "/" in img:
            shape["image_path_sep"]["slash"] += 1
        else:
            shape["image_path_sep"]["none" if not img else "bare"] += 1
        if "." in img:
            shape["image_ext"][img.rsplit(".", 1)[1].lower()] += 1
        has_image = rid in image_ids
        if img and not has_image:
            shape["image_ref_missing_file"] += 1

        ings = r.get("ingredients") or []
        steps = r.get("steps") or []
        if not ings:
            shape["empty_ingredients"] += 1
        if not steps:
            shape["empty_steps"] += 1
        for i in ings:
            total_rows += 1
            ingredient_ids.add(i.get("ingredient_id"))
            for k in set(i) - {"ingredient_id", "ingredient", "quantity", "unit", "prep"}:
                shape["ingredient_extra_keys"][k] += 1
            q, u = i.get("quantity"), i.get("unit")
            shape["ingredient_quantity_types"][describe_type(q)] += 1
            if q is not None and not u:
                shape["ingredient_unit_null_with_qty"] += 1
            if q is None and u:
                shape["ingredient_qty_null_with_unit"] += 1
            if i.get("prep") is None:
                shape["prep_null"] += 1
            key = ing_key(i)
            if not key:
                continue
            name_count[key] += 1
            name_display[key][i.get("ingredient").strip()] += 1
            unit = u or "(none)"
            unit_count[unit] += 1
            name_unit_rows[key][unit] += 1
            if isinstance(q, (int, float)):
                name_qty[key][unit].append(float(q))
            else:
                name_qty[key][unit]  # record the unit even without a quantity

        variants = r.get("macro_variants") or []
        for v in variants:
            shape["variant_names"][v.get("variant_name")] += 1
            vk = (v.get("nutrition") or {}).get("calories")
            if vk is not None and nb.get("calories") is not None and vk != nb.get("calories"):
                shape["variant_kcal_differs_from_batch"] += 1

        title = r.get("title") or ""
        by_title[norm_name(title)].append({
            "id": rid, "title": title, "ingredients": ings,
            "kcal": nb.get("calories"),
        })
        nutrition_rows.append({
            "id": rid, "title": title,
            "batch_kcal": nb.get("calories"),
            "protein_g": nb.get("protein_g"), "fat_g": nb.get("fat_g"),
            "total_carbs_g": nb.get("total_carbs_g"),
            "net_carbs_g": nb.get("net_carbs_g"), "fiber_g": nb.get("fiber_g"),
            "atwater_total": atwater(nb, "total_carbs_g"),
            "atwater_net": atwater(nb, "net_carbs_g"),
            "variant_count": len(variants),
            "ingredient_count": len(ings), "step_count": len(steps),
            "prep_time_minutes": r.get("prep_time_minutes"),
            "image_present": int(has_image),
            "title_group_size": 0,
        })

    trunc = getattr(stream_records, "last_stats", {}).get("truncated_tail_bytes", 0)

    # ingredient_names.csv
    with open(args.out / "ingredient_names.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["name", "normalized", "occurrences", "units_seen",
                    "unit", "unit_occurrences", "qty_n", "qty_min", "qty_median", "qty_max"])
        for key, n in name_count.most_common():
            display = name_display[key].most_common(1)[0][0]
            units = name_qty[key]
            units_seen = ";".join(sorted(units))
            for unit, qs in sorted(units.items(), key=lambda kv: -len(kv[1])):
                occ = name_unit_rows[key][unit]
                row = [display, key, n, units_seen, unit, occ, len(qs)]
                if qs:
                    row += [min(qs), statistics.median(qs), max(qs)]
                else:
                    row += ["", "", ""]
                w.writerow(row)

    # diet_variant_groups.json
    groups = []
    swap_counter = Counter()
    sizes = Counter()
    for key, members in by_title.items():
        if len(members) < 2:
            continue
        members.sort(key=lambda m: m["id"])
        base = members[0]
        base_set = {ing_key(i): i for i in base["ingredients"]}
        sizes[len(members)] += 1
        diffs = []
        for m in members[1:]:
            m_set = {ing_key(i): i for i in m["ingredients"]}
            removed = [ing_label(base_set[k]) for k in base_set if k not in m_set]
            added = [ing_label(m_set[k]) for k in m_set if k not in base_set]
            qty_changed = [
                f"{base_set[k].get('ingredient')}: {base_set[k].get('quantity')}"
                f" -> {m_set[k].get('quantity')} {m_set[k].get('unit') or ''}".strip()
                for k in base_set if k in m_set
                and (base_set[k].get("quantity"), base_set[k].get("unit"))
                != (m_set[k].get("quantity"), m_set[k].get("unit"))
            ]
            rem_names = [base_set[k].get("ingredient") for k in base_set if k not in m_set]
            add_names = [m_set[k].get("ingredient") for k in m_set if k not in base_set]
            swaps = []
            if len(rem_names) == len(add_names) and rem_names:
                # Pair in recipe order, which is how the export lists them.
                swaps = [f"{a} -> {b}" for a, b in zip(rem_names, add_names)]
                swap_counter.update(swaps)
            diffs.append({"id": m["id"], "kcal": m["kcal"], "removed": removed,
                          "added": added, "quantity_changed": qty_changed,
                          "paired_swaps": swaps})
        groups.append({"title": base["title"], "size": len(members),
                       "base_id": base["id"], "base_kcal": base["kcal"],
                       "member_ids": [m["id"] for m in members], "diffs": diffs})
    groups.sort(key=lambda g: -g["size"])
    with open(args.out / "diet_variant_groups.json", "w", encoding="utf-8") as f:
        json.dump({"groups": groups,
                   "swap_frequency": swap_counter.most_common()},
                  f, indent=2, ensure_ascii=False)

    # nutrition_stats.csv
    group_size = {k: len(v) for k, v in by_title.items()}
    for row in nutrition_rows:
        row["title_group_size"] = group_size[norm_name(row["title"])]
    with open(args.out / "nutrition_stats.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=list(nutrition_rows[0]) if nutrition_rows else ["id"])
        w.writeheader()
        for row in nutrition_rows:
            w.writerow({k: (round(v, 4) if isinstance(v, float) else v) for k, v in row.items()})

    # summary.json: aggregates only, no recipe or ingredient text.
    def dist(xs):
        xs = sorted(x for x in xs if x is not None)
        if not xs:
            return None
        q = statistics.quantiles(xs, n=20) if len(xs) > 1 else [xs[0]] * 19
        return {"n": len(xs), "min": round(xs[0], 3), "p5": round(q[0], 3),
                "p25": round(q[4], 3), "median": round(statistics.median(xs), 3),
                "p75": round(q[14], 3), "p95": round(q[18], 3), "max": round(xs[-1], 3)}

    real = [r for r in nutrition_rows if r["batch_kcal"] and r["ingredient_count"]]
    at_total = [r["atwater_total"] for r in real]
    at_net = [r["atwater_net"] for r in real]
    vcounts = [r["variant_count"] for r in nutrition_rows]
    summary = {
        "recipes_parsed": len(nutrition_rows),
        "truncated_tail_bytes": trunc,
        "distinct_ids": len(seen_ids),
        "ingredient_rows": total_rows,
        "distinct_ingredient_ids": len(ingredient_ids),
        "distinct_ingredient_names_normalized": len(name_count),
        "distinct_ingredient_names_raw": sum(len(c) for c in name_display.values()),
        "names_seen_once": sum(1 for n in name_count.values() if n == 1),
        "units": {u: {"rows": c, "pct": pct(c, total_rows)} for u, c in unit_count.most_common()},
        "names_with_multiple_units": sum(1 for u in name_qty.values() if len(u) > 1),
        "title_groups_size_ge2": len(groups),
        "recipes_in_title_groups": sum(g["size"] for g in groups),
        "distinct_titles": len(by_title),
        "title_group_size_hist": dict(sorted(sizes.items())),
        "distinct_paired_swaps": len(swap_counter),
        "batch_kcal": dist([r["batch_kcal"] for r in real]),
        "atwater_ratio_total_carbs": dist(at_total),
        "atwater_ratio_net_carbs": dist(at_net),
        "atwater_total_within_5pct": pct(sum(1 for x in at_total if x and abs(x - 1) <= .05), len(at_total)),
        "atwater_net_within_5pct": pct(sum(1 for x in at_net if x and abs(x - 1) <= .05), len(at_net)),
        "variant_count": dist(vcounts),
        "recipes_with_no_variants": sum(1 for v in vcounts if v == 0),
        "distinct_variant_names": len(shape["variant_names"]),
        "image_present": sum(r["image_present"] for r in nutrition_rows),
        "image_files_on_disk": len(image_ids),
        "shape": {
            "missing_keys": dict(shape["missing_keys"]),
            "extra_keys": dict(shape["extra_keys"]),
            "field_types": {k: dict(v) for k, v in shape["field_types"].items()},
            "servings_values": dict(shape["servings_values"]),
            "batch_equals_per_serving": shape["batch_equals_per_serving"],
            "image_path_sep": dict(shape["image_path_sep"]),
            "image_ext": dict(shape["image_ext"]),
            "image_ref_missing_file": shape["image_ref_missing_file"],
            "placeholder_nutrition_all_equal": shape["placeholder_nutrition"],
            "zero_or_null_kcal": shape["zero_kcal"],
            "empty_ingredients": shape["empty_ingredients"],
            "empty_steps": shape["empty_steps"],
            "ingredient_quantity_types": dict(shape["ingredient_quantity_types"]),
            "ingredient_qty_without_unit": shape["ingredient_unit_null_with_qty"],
            "ingredient_unit_without_qty": shape["ingredient_qty_null_with_unit"],
            "ingredient_prep_null": shape["prep_null"],
            "ingredient_extra_keys": dict(shape["ingredient_extra_keys"]),
            "duplicate_ids": shape["duplicate_ids"],
            "variant_kcal_differs_from_batch": shape["variant_kcal_differs_from_batch"],
        },
    }
    with open(args.out / "summary.json", "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
    json.dump(summary, sys.stdout, indent=2)
    print()
    return 0


if __name__ == "__main__":
    sys.exit(main())
