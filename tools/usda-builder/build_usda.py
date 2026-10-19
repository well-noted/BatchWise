#!/usr/bin/env python3
"""Build build/usda/foods.sqlite from USDA FoodData Central CSV releases.

Downloads the latest Foundation Foods and SR Legacy CSV zips (cached under
build/usda/downloads/), keeps only foundation_food and sr_legacy_food rows,
and writes one row per food with nutrients per 100 g edible portion plus
normalised household portions. See README.md for the schema and options.
"""
from __future__ import annotations

import argparse
import csv
import io
import json
import re
import sqlite3
import sys
import urllib.request
import zipfile
from collections import Counter
from pathlib import Path

DOWNLOAD_PAGE = "https://fdc.nal.usda.gov/download-datasets/"
BASE = "https://fdc.nal.usda.gov"

SCHEMA = """
CREATE TABLE food (
  fdc_id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  data_type TEXT NOT NULL,          -- 'foundation' | 'sr_legacy'
  category TEXT,
  kcal REAL, protein_g REAL, fat_g REAL, carbs_total_g REAL,
  fiber_g REAL, sugar_g REAL, sodium_mg REAL, sat_fat_g REAL
);                                  -- all nutrients per 100 g edible portion
CREATE TABLE portion (
  fdc_id INTEGER NOT NULL REFERENCES food(fdc_id),
  unit TEXT NOT NULL,               -- normalized: 'cup','tbsp','tsp','item','slice','clove',...
  amount REAL NOT NULL,             -- e.g. 1.0
  gram_weight REAL NOT NULL,
  modifier TEXT                     -- e.g. 'large', 'chopped'
);
CREATE VIRTUAL TABLE food_fts USING fts5(name, content='food', content_rowid='fdc_id');
CREATE INDEX portion_fdc_id ON portion(fdc_id);
"""

# Column -> nutrient ids in priority order.
NUTRIENTS = {
    "kcal": (1008, 2047, 2048),
    "protein_g": (1003,),
    "fat_g": (1004,),
    "carbs_total_g": (1005,),
    "fiber_g": (1079,),
    "sugar_g": (2000, 1063),
    "sodium_mg": (1093,),
    "sat_fat_g": (1258,),
}
DATA_TYPES = {"foundation_food": "foundation", "sr_legacy_food": "sr_legacy"}

UNIT_ALIASES = {
    "cup": "cup", "cups": "cup",
    "tablespoon": "tbsp", "tablespoons": "tbsp", "tbsp": "tbsp",
    "teaspoon": "tsp", "teaspoons": "tsp", "tsp": "tsp",
    "fl oz": "fl_oz", "fluid ounce": "fl_oz", "oz": "oz", "ounce": "oz",
    "lb": "lb", "pound": "lb", "g": "g", "gram": "g", "kg": "kg",
    "ml": "ml", "milliliter": "ml", "l": "l", "liter": "l",
    "pint": "pint", "quart": "quart", "gallon": "gallon",
    "slice": "slice", "slices": "slice",
    "clove": "clove", "cloves": "clove",
    "piece": "piece", "pieces": "piece",
    "item": "item", "each": "item", "unit": "item", "whole": "item",
    "leaf": "leaf", "leaves": "leaf", "stalk": "stalk", "sprig": "sprig",
    "serving": "serving", "package": "package", "can": "can", "jar": "jar",
    "bottle": "bottle", "container": "container", "packet": "packet",
    "scoop": "scoop", "bar": "bar", "strip": "strip", "link": "link",
    "patty": "patty", "fillet": "fillet", "steak": "steak", "roast": "roast",
    "spear": "spear", "head": "head", "ear": "ear", "stick": "stick",
    "cubic inch": "cubic_inch", "inch": "inch", "egg": "item", "fruit": "item",
}
SIZE_WORDS = ("extra large", "jumbo", "large", "medium", "small", "extra small")


def latest_urls(page: str) -> dict:
    found = {}
    for kind, pat in (("foundation", r'/fdc-datasets/FoodData_Central_foundation_food_csv_[^"\']+\.zip'),
                      ("sr_legacy", r'/fdc-datasets/FoodData_Central_sr_legacy_food_csv_[^"\']+\.zip')):
        hits = sorted(set(re.findall(pat, page)))
        if not hits:
            raise SystemExit(f"Could not find a {kind} CSV link on {DOWNLOAD_PAGE}; pass --{kind.replace('_', '-')}-url")
        found[kind] = BASE + hits[-1]  # names end in a sortable date
    return found


def download(url: str, dest_dir: Path) -> Path:
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / url.rsplit("/", 1)[1].replace("%20", "_")
    if dest.exists() and dest.stat().st_size > 0:
        print(f"cached   {dest.name}")
        return dest
    print(f"download {url}")
    tmp = dest.with_suffix(".part")
    req = urllib.request.Request(url, headers={"User-Agent": "batchwise-usda-builder"})
    with urllib.request.urlopen(req) as r, open(tmp, "wb") as f:
        while chunk := r.read(1 << 20):
            f.write(chunk)
    tmp.replace(dest)
    return dest


def reader(zf: zipfile.ZipFile, table: str):
    name = next((n for n in zf.namelist() if n.endswith(f"/{table}.csv") or n == f"{table}.csv"), None)
    if name is None:
        return iter(())
    return csv.DictReader(io.TextIOWrapper(zf.open(name), encoding="utf-8", newline=""))


def int_or_none(s):
    try:
        return int(s)
    except (TypeError, ValueError):
        return None


def num(s):
    try:
        return float(s) if s not in (None, "") else None
    except ValueError:
        return None


def normalize_portion(unit_name: str, modifier: str, description: str):
    """Return (unit, modifier) from FDC's measure unit and free-text modifier.

    SR Legacy puts everything in `modifier` with unit 'undetermined' (e.g.
    "cup, chopped", "large", "fl oz"); Foundation uses real measure units.
    """
    unit_name = (unit_name or "").strip().lower()
    text = (modifier or "").strip()
    if unit_name in ("", "undetermined") and not text:
        text = (description or "").strip()
    if unit_name and unit_name != "undetermined":
        unit = UNIT_ALIASES.get(unit_name, unit_name.replace(" ", "_"))
        return unit, (text or None)
    low = text.lower()
    for size in SIZE_WORDS:
        if low == size or low.startswith(size + " ") or low.startswith(size + ","):
            return "item", text
    for alias in sorted(UNIT_ALIASES, key=len, reverse=True):
        if low == alias or re.match(re.escape(alias) + r"\b", low):
            rest = text[len(alias):].lstrip(" ,") or None
            return UNIT_ALIASES[alias], rest
    if not low:
        return None, None
    head = re.split(r"[ ,(]", low, 1)[0]
    rest = text[len(head):].lstrip(" ,") or None
    return head, rest


def load_dataset(zf: zipfile.ZipFile, foods: dict, portions: list, stats: Counter):
    categories = {r["id"]: r["description"] for r in reader(zf, "food_category")}
    units = {r["id"]: r["name"] for r in reader(zf, "measure_unit")}
    kept = set()
    for r in reader(zf, "food"):
        dt = DATA_TYPES.get(r["data_type"])
        if not dt:
            continue
        fid = int(r["fdc_id"])
        kept.add(fid)
        foods[fid] = {"fdc_id": fid, "name": r["description"].strip(), "data_type": dt,
                      "category": categories.get(r["food_category_id"], r["food_category_id"] or None),
                      "_n": {}}
    wanted = {i for ids in NUTRIENTS.values() for i in ids} | {1050}
    for r in reader(zf, "food_nutrient"):
        fid = int_or_none(r["fdc_id"])
        if fid not in kept:
            continue
        nid = int_or_none(r["nutrient_id"])
        if nid in wanted:
            amt = num(r["amount"])
            if amt is not None:
                foods[fid]["_n"][nid] = amt
    for r in reader(zf, "food_portion"):
        fid = int_or_none(r["fdc_id"])
        if fid not in kept:
            continue
        amount, grams = num(r["amount"]), num(r["gram_weight"])
        if not grams or grams <= 0:
            stats["portion_skipped_no_grams"] += 1
            continue
        unit, modifier = normalize_portion(units.get(r["measure_unit_id"], ""), r.get("modifier"),
                                           r.get("portion_description"))
        if not unit:
            stats["portion_skipped_no_unit"] += 1
            continue
        portions.append((fid, unit, amount if amount and amount > 0 else 1.0, grams, modifier))
        stats[f"portion_unit:{unit}"] += 1


def resolve_nutrients(foods: dict, stats: Counter, carbs_by_summation: bool):
    for f in foods.values():
        n = f.pop("_n")
        for col, ids in NUTRIENTS.items():
            f[col] = next((n[i] for i in ids if i in n), None)
            if col == "kcal" and f[col] is not None and 1008 not in n:
                stats["kcal_from_atwater_factor_ids"] += 1
        if f["carbs_total_g"] is None and carbs_by_summation and 1050 in n:
            f["carbs_total_g"] = n[1050]
            stats["carbs_from_1050_summation"] += 1
        if f["kcal"] is None:
            if None not in (f["protein_g"], f["fat_g"], f["carbs_total_g"]):
                f["kcal"] = round(f["protein_g"] * 4 + f["carbs_total_g"] * 4 + f["fat_g"] * 9, 1)
                stats["kcal_computed_atwater"] += 1
            else:
                stats["kcal_missing"] += 1


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out", type=Path, default=Path("build/usda/foods.sqlite"))
    ap.add_argument("--downloads", type=Path, default=Path("build/usda/downloads"))
    ap.add_argument("--foundation-url")
    ap.add_argument("--sr-legacy-url")
    ap.add_argument("--no-carbs-by-summation", action="store_true",
                    help="don't fill carbs_total_g from nutrient 1050 when 1005 is absent")
    ap.add_argument("--match", type=Path,
                    help="CSV with a 'name' column (e.g. ingredient_names.csv) to match against the FTS index")
    ap.add_argument("--match-out", type=Path, help="where to write the top-3 candidates CSV")
    args = ap.parse_args(argv)

    urls = {"foundation": args.foundation_url, "sr_legacy": args.sr_legacy_url}
    if not all(urls.values()):
        with urllib.request.urlopen(urllib.request.Request(
                DOWNLOAD_PAGE, headers={"User-Agent": "batchwise-usda-builder"})) as r:
            page = r.read().decode("utf-8", "replace")
        found = latest_urls(page)
        urls = {k: v or found[k] for k, v in urls.items()}

    foods, portions, stats = {}, [], Counter()
    sources = {}
    for kind, url in urls.items():
        path = download(url, args.downloads)
        sources[kind] = path.name
        with zipfile.ZipFile(path) as zf:
            load_dataset(zf, foods, portions, stats)
    resolve_nutrients(foods, stats, not args.no_carbs_by_summation)

    args.out.parent.mkdir(parents=True, exist_ok=True)
    if args.out.exists():
        args.out.unlink()
    db = sqlite3.connect(args.out)
    db.executescript(SCHEMA)
    cols = ["fdc_id", "name", "data_type", "category", *NUTRIENTS]
    db.executemany(f"INSERT INTO food ({','.join(cols)}) VALUES ({','.join('?' * len(cols))})",
                   ([f[c] for c in cols] for f in sorted(foods.values(), key=lambda f: f["fdc_id"])))
    db.executemany("INSERT INTO portion VALUES (?,?,?,?,?)", portions)
    db.execute("INSERT INTO food_fts(food_fts) VALUES('rebuild')")
    db.commit()

    total = len(foods)
    complete = sum(1 for f in foods.values()
                   if None not in (f["kcal"], f["protein_g"], f["fat_g"], f["carbs_total_g"]))
    with_portion = len({p[0] for p in portions})
    db.execute("VACUUM")
    db.close()
    report = {
        "sources": sources,
        "foods": total,
        "by_type": dict(Counter(f["data_type"] for f in foods.values())),
        "complete_macros": complete,
        "complete_macros_pct": round(100 * complete / total, 1) if total else 0,
        "with_portion": with_portion,
        "with_portion_pct": round(100 * with_portion / total, 1) if total else 0,
        "portions": len(portions),
        "file_bytes": args.out.stat().st_size,
        "kcal_computed_atwater": stats["kcal_computed_atwater"],
        "kcal_from_atwater_factor_ids": stats["kcal_from_atwater_factor_ids"],
        "kcal_missing": stats["kcal_missing"],
        "carbs_from_1050_summation": stats["carbs_from_1050_summation"],
        "missing_by_column": {c: sum(1 for f in foods.values() if f[c] is None) for c in NUTRIENTS},
        "portion_units_top": dict(Counter({k[13:]: v for k, v in stats.items()
                                           if k.startswith("portion_unit:")}).most_common(20)),
        "portions_skipped": stats["portion_skipped_no_grams"] + stats["portion_skipped_no_unit"],
    }
    (args.out.parent / "build_report.json").write_text(json.dumps(report, indent=2))
    print(json.dumps(report, indent=2))

    if args.match:
        match_names(args.out, args.match, args.match_out or args.match.with_name("ingredient_fdc_candidates.csv"))
    return 0


PREP_WORDS = {"minced", "chopped", "diced", "sliced", "uncooked", "cooked", "fresh",
              "paste", "plain", "or", "and", "of", "with", "for", "to", "taste", "fat", "free",
              "low", "light", "large", "medium", "small", "optional", "frozen", "canned", "dried"}
SINGULAR = {"eggs": "egg", "tomatoes": "tomato", "potatoes": "potato", "berries": "berry"}


def tokens(text: str) -> list:
    out = []
    for t in re.findall(r"[a-z]+", text.lower()):
        t = SINGULAR.get(t, t[:-1] if len(t) > 4 and t.endswith("s") and not t.endswith("ss") else t)
        if len(t) > 1:
            out.append(t)
    return out


def core_tokens(name: str) -> list:
    """Tokens that identify the food: text before the first comma or '(',
    minus preparation words. Falls back to all tokens."""
    head = re.split(r"[,(]| or ", name, 1)[0]
    core = [t for t in tokens(head) if t not in PREP_WORDS]
    return core or tokens(name)


def score(core: list, all_toks: list, row) -> float:
    fdc_toks = tokens(row[1])
    fset = set(fdc_toks)
    coverage = sum(1 for t in core if t in fset) / len(core)
    extra = sum(1 for t in all_toks if t in fset and t not in core) * 0.1
    head = set(tokens(row[1].split(",")[0]))
    s = coverage * 3 + extra
    s += 0.6 if head & set(core) else 0
    s += 0.4 if "raw" in fset else 0
    s += 0.3 if row[2] == "foundation" else 0
    s -= 0.04 * len(fdc_toks)                      # prefer generic, short names
    s -= 0.8 if re.search(r"[A-Z]{3,}", row[1]) else 0   # brand names are upper-case
    return s


def match_names(db_path: Path, names_csv: Path, out_csv: Path):
    db = sqlite3.connect(db_path)
    with open(names_csv, encoding="utf-8", newline="") as f:
        names = list(dict.fromkeys(r["name"] for r in csv.DictReader(f)))
    hits = 0
    with open(out_csv, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["name", "rank", "fdc_id", "fdc_name", "data_type", "category", "kcal", "score"])
        for name in names:
            core, all_toks = core_tokens(name), tokens(name)
            pool = {}
            for toks in (core, all_toks):
                if not toks:
                    continue
                q = " OR ".join(f'"{t}"*' for t in dict.fromkeys(toks))
                for r in db.execute(
                        "SELECT f.fdc_id, f.name, f.data_type, f.category, f.kcal "
                        "FROM food_fts JOIN food f ON f.fdc_id = food_fts.rowid "
                        "WHERE food_fts MATCH ? ORDER BY bm25(food_fts) LIMIT 200", (q,)):
                    pool[r[0]] = r
            ranked = sorted(pool.values(), key=lambda r: -score(core, all_toks, r))[:3]
            if ranked:
                hits += 1
            for i, r in enumerate(ranked, 1):
                w.writerow([name, i, *r, round(score(core, all_toks, r), 3)])
            if not ranked:
                w.writerow([name, "", "", "", "", "", "", ""])
    print(f"matched {hits}/{len(names)} names -> {out_csv}")


if __name__ == "__main__":
    sys.exit(main())
