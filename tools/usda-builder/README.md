# usda-builder

Builds `build/usda/foods.sqlite`, the compact nutrition database bundled with
BatchWise, from USDA FoodData Central (public domain).

The Android app ships a copy as `app-android/src/main/assets/foods.sqlite`,
which is committed so a fresh clone builds a working app (see
`app-android/src/main/assets/README.md`). Other `.sqlite` files and `build/`
are gitignored.

## Run

Python 3.11+, standard library only.

```bash
python tools/usda-builder/build_usda.py
```

The script reads https://fdc.nal.usda.gov/download-datasets/, picks the newest
**Foundation Foods** and **SR Legacy** CSV zips, and caches them in
`build/usda/downloads/`. You can pin a release with `--foundation-url` and
`--sr-legacy-url`.

The build also writes `build/usda/build_report.json`, which holds the food
count, macro completeness, portion coverage and file size.

| Option | Default | Purpose |
| --- | --- | --- |
| `--out` | `build/usda/foods.sqlite` | Output database |
| `--downloads` | `build/usda/downloads` | Zip cache |
| `--foundation-url`, `--sr-legacy-url` | newest on the download page | Pin a release |
| `--no-carbs-by-summation` | off | Leave `carbs_total_g` empty when only nutrient 1050 is present |
| `--match CSV` | none | After the build, write the top 3 FTS candidates for each `name` in CSV |
| `--match-out CSV` | next to `--match` | Where the candidates go |

`--match` is for matching a user's private ingredient names, for example the
output of `tools/export-analyze`. Write the results to `data/private/` and never
commit them.

## What goes in

- `food` rows with `data_type` `foundation_food` or `sr_legacy_food`. Sample,
  sub-sample and market-acquisition rows from the Foundation zip are dropped.
- Nutrients are per 100 g edible portion:

  | Column | Nutrient id (in priority order) |
  | --- | --- |
  | `kcal` | 1008, then 2047, then 2048 (Atwater general/specific) |
  | `protein_g` | 1003 |
  | `fat_g` | 1004 |
  | `carbs_total_g` | 1005, then 1050 (carbohydrate by summation; Foundation only) |
  | `fiber_g` | 1079 |
  | `sugar_g` | 2000, then 1063 |
  | `sodium_mg` | 1093 |
  | `sat_fat_g` | 1258 |

  If kcal is still missing and P, C and F are all present, the script computes
  `P*4 + C*4 + F*9` and counts the food under `kcal_computed_atwater`.
- `portion` rows have a normalised `unit`: `cup`, `tbsp`, `tsp`, `fl_oz`, `oz`,
  `lb`, `item`, `slice`, `clove`, `piece`, `serving`, and so on. The rest of the
  text goes in `modifier`.
  - SR Legacy stores the unit in its free-text modifier (`"cup, chopped"`).
    The script parses it.
  - Size words such as `large` and `medium` become `unit='item'`, with the size
    in `modifier`.
- `food_fts` is an FTS5 index over `food.name`. The script rebuilds it after
  loading.

## Schema

The schema is fixed, and the engine's `Food` model mirrors it. See
`SCHEMA` in `build_usda.py`. There is one extra index, `portion(fdc_id)`.
