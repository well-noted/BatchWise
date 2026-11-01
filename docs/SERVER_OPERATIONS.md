# Running the server on Windows without breaking it on rebuild

Never run the server out of `server\build\install`. Rebuilding replaces the jars
under a running server and it dies with `NoClassDefFoundError`. Use the launcher
instead: it builds, copies the result to its own versioned folder, and runs the
server from that copy. A rebuild only ever writes a new folder.

Everything below is typed in PowerShell from the repo folder (the one with
`gradlew.bat`).

## Everyday use

Build a new release (the running server is not touched):

```powershell
.\scripts\batchwise-server.ps1 build
```

Switch the running server to the newest release (stops the old one, starts the new one):

```powershell
.\scripts\batchwise-server.ps1 restart -DataDir C:\Users\tetuo\BatchWise\server-test\data
```

Other actions:

```powershell
.\scripts\batchwise-server.ps1 status      # current release, running pid, releases kept
.\scripts\batchwise-server.ps1 stop
.\scripts\batchwise-server.ps1 start -DataDir C:\path\to\data
.\scripts\batchwise-server.ps1 releases    # newest first
.\scripts\batchwise-server.ps1 use 20261030-140509-abc1234   # roll back to an older release, then run restart
.\scripts\batchwise-server.ps1 prune       # delete all but the newest 3
```

Add `-DryRun` to any of them to print what it would do without doing it.

## How it works

- Releases live in `server-run\releases\<yyyyMMdd-HHmmss>-<git sha>` (git-ignored).
  Override the folder with `-ServerHome` or the `BATCHWISE_SERVER_HOME` variable.
- `server-run\current.txt` names the release `start`/`restart` will run. `build` points it at the new release.
- `server-run\server.pid` is the running server; its output goes to `server-run\server.log` and `server.err.log`.
- Only the newest 3 releases are kept. The current release and the one running are never deleted.
- `build` refuses to run if any server is running from `server\build\install\batchwise-server`
  (for example one started with the old `run-server.ps1`). Stop that one first, then use `restart`.
- The data directory is `-DataDir`, else the `BATCHWISE_DATA_DIR` already set, else `server-run\data`.
  Pass the folder your existing data is in the first time (as in the `restart` example above).
- Other settings (port, public URL, Walmart keys…) are the usual `BATCHWISE_*` environment variables; see [SERVER.md](SERVER.md).

Windows has no SIGTERM, so `stop` ends the process tree. The server writes every
change to disk before it answers, so a stop never loses an acknowledged change.

## The web app

`build` also builds the browser app (the `:web` module) into the server jar, so
there's still one command. The first build after pulling it takes a minute or
two longer while Gradle fetches the Kotlin/JS libraries. No Node.js is needed to
build. After `restart`, open `http://localhost:8484/app/` (or the tailnet
address on port 8443, see [SERVER.md](SERVER.md#the-web-app-browser)). Browsers
that have the app open pick up the new version at their next reload.

Sign a browser in with a code from the current release:

```powershell
$rel = Get-Content C:\Users\tetuo\BatchWise\server-test\server-run\current.txt
$env:BATCHWISE_DATA_DIR = 'C:\Users\tetuo\BatchWise\server-test\data'
& "C:\Users\tetuo\BatchWise\server-test\server-run\releases\$rel\bin\batchwise-server.bat" pair --browser --person Thomas
```

Running the web app's own tests (`.\gradlew.bat :web:jsNodeTest`) downloads
Node.js into Gradle's cache the first time. Only the tests need it.

**Use one server home.** The launcher keeps its releases and `server.pid` in its
server home (`-ServerHome`, `BATCHWISE_SERVER_HOME`, or `server-run` next to the
repo). A `restart` from a different home can't see the running server, so the new
one fails to start with "Address already in use" while the old one keeps
answering. Set `BATCHWISE_SERVER_HOME` once for your user, along with the other
settings, so every PowerShell window agrees:

```powershell
[Environment]::SetEnvironmentVariable('BATCHWISE_SERVER_HOME', 'C:\Users\tetuo\BatchWise\server-test\server-run', 'User')
[Environment]::SetEnvironmentVariable('BATCHWISE_ALLOWED_HOSTS', 'surface-studio.tailfdd689.ts.net,192.168.86.31', 'User')
[Environment]::SetEnvironmentVariable('BATCHWISE_OAUTH_BASE_URL', 'https://surface-studio.tailfdd689.ts.net', 'User')
```

## Checking the launcher's logic

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\Test-ServerLauncher.ps1
```

## Health check

`GET /health` needs no token and returns `{"status":"ok","version":"…"}`.
`GET /api/health` (also open) adds recipe and food-database counts.

For running in a container on a NAS, see [TRUENAS.md](TRUENAS.md).
