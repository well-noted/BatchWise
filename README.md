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
| `app-android/` | Android app (coming next). |
| `server/` | Optional self-hosted REST and MCP server for agents (Docker-ready). Sync comes later. |
