<div align="center">

<img src="docs/media/icon.png" alt="BatchWise" width="96" height="96">

# BatchWise

**Meal prep for the way you actually cook: plan the week, cook in batches, and let everyone eat their own portion.**

An open-source Android app with per-person calorie and macro portions, flexible eating days, a batch cook mode with timers, a kitchen inventory and multi-store shopping lists. No account, no sign-in, no recipe data baked in. Everything stays on your phone.

[**Website**](https://well-noted.github.io/BatchWise/) · [**Download the APK**](https://github.com/well-noted/BatchWise/releases/latest) · [Install guide](#install) · [Optional server](#optional-self-hosted-server) · [Build from source](#build-from-source)

<br>

<img src="docs/media/plan-a-week.gif" alt="Planning a week of meals in BatchWise" width="250">&nbsp;&nbsp;&nbsp;<img src="docs/media/cooking-mode.gif" alt="Cooking Mode walking through a batch of three recipes with timers" width="250">&nbsp;&nbsp;&nbsp;<img src="docs/media/shopping-list.gif" alt="Checking items off a shopping list grouped by aisle" width="250">

<sub>Planning a week &nbsp;·&nbsp; Cooking a whole batch with timers &nbsp;·&nbsp; Shopping by aisle. Recorded from the real app on an Android emulator.</sub>

</div>

---

## Why BatchWise

Most meal-prep apps give you one recipe and one portion. BatchWise starts from a different place: a **household** of people who each eat a different amount, cooking **several recipes at once** so the week is covered.

- **Portions sized to each person.** Give everyone a daily calorie goal and a macro profile. A recipe cooked for two shows each person's own portion in calories and in real amounts (`Sam eats 732 cal a portion, Alex 607`), and the ingredient list is scaled to the whole batch.
- **Cook once, eat for days.** Pick the days and meals, choose how many days each recipe should cover, and BatchWise builds the week and tells you which recipes to prep together.
- **A prep session, not a recipe.** *Prep session* merges the recipes you picked into one timed cooking run. *Cooking Mode* walks through every step across all of them, starts hands-free timers, and shows exactly the ingredients each step needs.
- **Flexible eating days.** Three meals and a snack, 16:8, one meal a day, or your own shape. Days are never locked, and you can plan, shop for, or edit any date range, past or future.
- **What's at home.** Track the fridge, freezer and pantry in counts and levels like *opened* or *low*, with use-by hints. Shopping lists subtract what you already have.
- **Shopping that matches the store.** Lists group by aisle and by store, and carry quantities in the units you choose, metric or imperial.
- **Works offline, on its own.** No account, no analytics, no server needed. Your recipes, photos and plans live on the phone.
- **Bring your own recipes.** Import from a web page, a BatchWise recipe file, or another app's export. A starter set is included in [`samples/`](samples/).

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/media/13-day.png" width="200" alt="Today: each person's calories, macros and planned meals"><br><sub><b>Today</b><br>calories, macros and meals per person</sub></td>
    <td align="center"><img src="docs/media/08-week.png" width="200" alt="Week view showing which days each recipe is cooked and eaten"><br><sub><b>Week</b><br>when each batch is cooked and eaten</sub></td>
    <td align="center"><img src="docs/media/09-prep-session.png" width="200" alt="Prep session with ingredients scaled for the whole batch"><br><sub><b>Prep session</b><br>several recipes, one cooking run</sub></td>
    <td align="center"><img src="docs/media/10-cooking-mode.png" width="200" alt="Cooking Mode step with the ingredients for that step"><br><sub><b>Cooking Mode</b><br>step by step, across recipes</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/media/14-recipe.png" width="200" alt="A recipe showing each person's portion and scaled ingredients"><br><sub><b>Recipe</b><br>each person's portion</sub></td>
    <td align="center"><img src="docs/media/12-shopping.png" width="200" alt="Shopping list grouped by aisle"><br><sub><b>Shopping</b><br>grouped by aisle and store</sub></td>
    <td align="center"><img src="docs/media/11-timers.png" width="200" alt="Kitchen timers running during cooking"><br><sub><b>Timers</b><br>hands-free, with alarms</sub></td>
    <td align="center"><img src="docs/media/03-recipes.png" width="200" alt="The recipe library"><br><sub><b>Recipes</b><br>your own library</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/media/07-your-plan.png" width="200" alt="A generated plan you can swap or remove meals from"><br><sub><b>Plan</b><br>swap anything you don't fancy</sub></td>
    <td align="center"><img src="docs/media/06-meal-prep.png" width="200" alt="Choosing how many days each recipe covers"><br><sub><b>Meal prep</b><br>how many days per batch</sub></td>
    <td align="center"><img src="docs/media/05-whos-eating.png" width="200" alt="Choosing who is eating which meals"><br><sub><b>Who's eating</b><br>per person, per meal</sub></td>
    <td align="center"><img src="docs/media/04-import.png" width="200" alt="Importing a recipe file"><br><sub><b>Import</b><br>recipe files, with one-tap undo</sub></td>
  </tr>
</table>

The recipes and photos in these screenshots come from [`samples/starter-recipes.batchwise.json`](samples/starter-recipes.batchwise.json). The recipes are original, and the pictures are simple illustrations.

## Install

BatchWise is an Android app (Android 8.0 / API 26 or newer). It isn't on an app store yet, so you install the APK directly.

1. On your phone, open the [latest release](https://github.com/well-noted/BatchWise/releases/latest) and download `BatchWise-<version>.apk`.
2. Open the downloaded file. Android asks permission to install apps from this source (your browser or Files app). Allow it just for this install.
3. Tap **Install**, then **Open**. A short setup asks who is eating, their calorie goals, and how you like to eat during the day. Every step can be skipped.
4. Add recipes. In **Recipes**, import from a web page or a file. To try the app with ready-made recipes, download [`starter-recipes.batchwise.json`](samples/starter-recipes.batchwise.json) to your phone, open it from **Files**, and choose BatchWise.
5. Tap **Create plan** on the Recipes tab, pick your days, and let it build the week.

**Updating:** install a newer APK over the old one. Your data is kept.

**Verifying:** each release lists the APK's SHA-256 checksum. Compare it with `sha256sum` (Linux, macOS) or `Get-FileHash` (Windows) before installing.

> The release APK is signed with a debug key because the project isn't on an app store. Android will warn that the app is from an unknown source. That is expected.

## Optional self-hosted server

The server is **optional**. The app does everything on its own. Run the server if you want to:

- **Sync** plans, recipes, shopping lists and the kitchen between phones in one household.
- Use **BatchWise in a browser** at `/app/`: browse recipes, plan the week, shop, and approve changes.
- Let **AI agents** plan meals, log what you ate, manage the inventory and fill carts through the [Model Context Protocol](https://modelcontextprotocol.io) or a REST API. Changes can be applied directly or queued as proposals you approve, and every change is audited and undoable.
- Subscribe a calendar app to your meal plan.

```sh
git clone https://github.com/well-noted/BatchWise && cd BatchWise
# edit docker-compose.yml: set BATCHWISE_ALLOWED_HOSTS to the name your devices use
docker compose up -d --build
```

Then pair a phone by scanning a code: `batchwise-server pair --url https://nas.your-tailnet.ts.net`. See [docs/SERVER.md](docs/SERVER.md) for configuration, tokens and permissions, Tailscale, and OAuth, and [docs/TRUENAS.md](docs/TRUENAS.md) for TrueNAS Scale.

## Build from source

Requirements: JDK 17 or newer and the Android SDK. Point Gradle at the SDK with `ANDROID_HOME` or a `local.properties` file containing `sdk.dir=...`. Android Studio writes that file for you.

```sh
./gradlew :app-android:assembleDebug
# the APK is app-android/build/outputs/apk/debug/app-android-debug.apk

./gradlew :app-android:installDebug      # install on a connected phone or emulator
```

On Windows, use `gradlew.bat` in place of `./gradlew`. Run the tests with:

```sh
./gradlew :core:jvmTest                  # shared engine: scaling, nutrition, planning, lists, importers
./gradlew :app-android:testDebugUnitTest # the Android app's logic
./gradlew :server:test                   # the optional server: REST, MCP, auth, proposals
```

CI ([`android.yml`](.github/workflows/android.yml), [`ci.yml`](.github/workflows/ci.yml)) runs these on every push.

## How it's built

| Module | Contents |
| --- | --- |
| [`core/`](core) | Kotlin Multiplatform engine shared by the app, the server and the browser app. Pure logic: scaling, nutrition, planning, shopping lists, importers. One source of truth for the math. |
| [`app-android/`](app-android) | The Android app (Jetpack Compose). Standalone, no server needed. |
| [`server/`](server) | The optional self-hosted server: REST, MCP, sync, OAuth, calendar feeds. Docker-ready. |
| [`web/`](web) | The browser version of BatchWise, a Kotlin/JS client the server serves at `/app/`. |
| [`site/`](site) | The project website, published with GitHub Pages. |
| [`samples/`](samples) | Original starter recipes to try the app with. |

Design and format documentation lives in [`docs/`](docs):

- [SPEC.md](docs/SPEC.md): what BatchWise is and the principles behind it
- [FORMAT.md](docs/FORMAT.md) and [recipe-file-format.md](docs/recipe-file-format.md): the JSON formats for backups and shared recipes
- [SYNC.md](docs/SYNC.md): how phones and the server stay in step
- [SERVER.md](docs/SERVER.md) and [SERVER_OPERATIONS.md](docs/SERVER_OPERATIONS.md): running the server
- [VOICE.md](docs/VOICE.md): hands-free control while cooking

## Privacy

BatchWise has no accounts, ads or analytics. Without a server, nothing leaves your phone except what you ask for: importing a recipe from a web page, looking up a barcode,. Recipes, photos, plans and the kitchen are stored on the device. With a server, data goes only to the server you run.

## Data

Nutrition for built-in foods comes from the USDA FoodData Central Foundation and SR Legacy datasets, which are in the public domain, and ships with the app as `foods.sqlite`. No third-party recipe data ships with BatchWise. See [docs/SHELF_LIFE_SOURCES.md](docs/SHELF_LIFE_SOURCES.md) for where storage guidance comes from.

## License

[MIT](LICENSE). Copyright (c) 2026 Thomas E Tuoti.
