# BatchWise

An open-source Android meal-prep planner with per-person macro balancing,
flexible eating days, batch cook mode, inventory and multi-store shopping
lists. An optional self-hosted server lets AI agents (via MCP or REST) plan,
cook-along, track and shop with you.

Status: design phase. See [docs/SPEC.md](docs/SPEC.md).

- Works standalone. No account, no sign-in.
- Optional server: one Docker container on your NAS, Pi or VPS (Tailscale
  friendly).
- Bring your own recipes: import from URLs, exports and datasets. No recipe data
  ships with the app.

## Development

Requires JDK 17+.

```
./gradlew :core:jvmTest     # shared engine: scaling, nutrition, planning, lists, importers
./gradlew :server:test      # self-hosted server: REST, MCP, auth, proposals
```

Running the server and connecting agents: [docs/SERVER.md](docs/SERVER.md).

| Module | Contents |
| --- | --- |
| `core/` | Kotlin Multiplatform engine shared by the app and the server. Pure logic, no I/O. |
| `app-android/` | Android app (Jetpack Compose). Works standalone, no server needed. |
| `server/` | Optional self-hosted REST and MCP server for agents (Docker-ready). Sync comes later. |

### Build and run the Android app

Requirements: JDK 17+ (Android Studio's bundled JBR works) and the Android SDK.
Point Gradle at the SDK with `ANDROID_HOME` or a `local.properties` file
containing `sdk.dir=...`. Android Studio writes that file for you.

```bash
./gradlew :app-android:assembleDebug
```

The APK is written to `app-android/build/outputs/apk/debug/app-android-debug.apk`.

To install and launch it on a connected phone (with USB debugging on) or a
running emulator:

```bash
./gradlew :app-android:installDebug
adb shell am start -n io.github.wellnoted.batchwise/.MainActivity
```

You can also open the project in Android Studio and run the `app-android`
configuration. On Windows, use `gradlew.bat` in place of `./gradlew`.

CI (`.github/workflows/android.yml`) runs
`./gradlew :app-android:testDebugUnitTest :app-android:assembleDebug` on every
push. `ci.yml` runs the core and server tests.
