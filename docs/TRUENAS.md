# BatchWise server on TrueNAS Scale

The server is one container with one data folder.

## This NAS (what is actually running)

The `batchwise` Custom App on TrueNAS Scale 25.04 (an Intel x86_64 box, so the image is `linux/amd64`) is a
two-container compose app, not the single container the sections below describe:

| Part | Setting |
| --- | --- |
| Server image | `batchwise-server:local`, `pull_policy: never` (loaded onto the NAS by hand, never pulled) |
| Sidecar | `tailscale/tailscale:stable`, hostname `batchwise`, tag `tag:batchwise`, config `/config/serve.json` |
| Network | the server uses the sidecar's network (`network_mode: service:tailscale`), so no ports are published on the NAS itself |
| Bind | `BATCHWISE_HOST=127.0.0.1`, `BATCHWISE_PORT=8484`; Tailscale Serve publishes it |
| User | `568:568` (the `apps` user), not uid 10001 |
| Data | host path `/mnt/Containers-VMs-and-Apps/apps/batchwise/data` → `/data` |
| Tailscale state | `.../apps/batchwise/tailscale/state` and `.../tailscale/config` |
| `BATCHWISE_ALLOWED_HOSTS` | `batchwise.your-tailnet.ts.net` |
| `BATCHWISE_PUBLIC_URL` | `https://batchwise.your-tailnet.ts.net:8443` |
| `BATCHWISE_OAUTH_BASE_URL` | the Funnel origin (see [SERVER.md](SERVER.md#sign-in-with-oauth-gemini-app-claudeai)) |
| Optional files | `walmart.env` (Walmart keys) and `tailscale/authkey.env`, both read if present |

Phones pair against `https://batchwise.your-tailnet.ts.net:8443`, never `nas.local:8484`.

**Updating this install.** Build or load the new image under the same tag, then redeploy the app. Check the running
image's build time first with `docker image inspect batchwise-server:local --format '{{.Created}}'` and compare it with
`git log`. A rebuild is needed only when `server/` or `core/` changed since then. A change that touches only
`app-android/` does not need one. The data dataset is untouched by a redeploy; take a snapshot first anyway.
Phones stay paired as long as the address and `tokens.json` stay the same.

The sections below are the generic recipe for a fresh install on another NAS. Do not follow them on this one: they
would replace the Tailscale setup above.

## 1. Get the image

On any machine with Docker (the repo's [Dockerfile](../Dockerfile) is multi-stage and needs only JDK 17 to build):

```sh
docker build -t batchwise-server:latest .
docker save batchwise-server:latest | gzip > batchwise-server.tar.gz
```

Then on the NAS: load the archive (`docker load`, or push the image to a registry
your NAS can reach and use that name below). Image architecture must match the NAS CPU.
A plain `docker build` makes an image for the machine it runs on only (the Dockerfile
does not build several architectures by itself). For another architecture use
`docker buildx build --platform linux/arm64 ...` (or `linux/amd64`).

## 2. Make the data folder

Create a dataset, e.g. `/mnt/tank/apps/batchwise`. The container runs as uid `10001`;
either give that user write access to the dataset, or set the app's *User and Group*
to a NAS user that owns it. Copy `foods.sqlite` (from `tools/usda-builder`) into it.
**Everything the server writes lives in this one folder.** Back it up.

## 3. Create the app (Apps → Discover Apps → Custom App)

| Setting | Value |
| --- | --- |
| Image | `batchwise-server`, tag `latest` |
| Port | container `8484` → node port `8484` (TCP) |
| Storage | host path `/mnt/tank/apps/batchwise` → mount path `/data` |
| Restart policy | unless stopped |
| Health check | `GET /health` on port 8484 (the image has its own too) |
| Stop grace period | 30 s (the server shuts down cleanly on SIGTERM) |

Environment variables (all optional; the defaults suit a container):

| Variable | Default | What to set it to |
| --- | --- | --- |
| `BATCHWISE_DATA_DIR` | `/data` in the image | leave as is; map your volume to `/data` |
| `BATCHWISE_HOST` | `0.0.0.0` | leave as is |
| `BATCHWISE_PORT` | `8484` | change only with the port mapping |
| `BATCHWISE_ALLOWED_HOSTS` | *(none)* | the names phones use, e.g. `nas.local,nas.tail1234.ts.net` (`*` turns the check off) |
| `BATCHWISE_PUBLIC_URL` | *(none)* | how phones reach it, e.g. `http://nas.local:8484`; goes into pairing QR codes |
| `BATCHWISE_OAUTH_BASE_URL` | *(none)* | the public Funnel origin for OAuth sign-in (Gemini app, claude.ai), e.g. `https://batchwise.your-tailnet.ts.net`; see [SERVER.md](SERVER.md#sign-in-with-oauth-gemini-app-claudeai) |
| `BATCHWISE_NAME` | `BatchWise` | shown on the phone when pairing |
| `BATCHWISE_ADMIN_TOKEN` | *(none)* | optional bootstrap admin token; prefer pairing |
| `BATCHWISE_FOODS_DB` | `/data/foods.sqlite` | only if the USDA database is elsewhere |
| `BATCHWISE_WALMART_CONSUMER_ID`, `_KEY_VERSION`, `_PRIVATE_KEY`, `_PUBLISHER_ID` | *(none)* | Walmart.io product search; put the PEM in the data folder and point `_PRIVATE_KEY` at `/data/walmart_private.pem` |

See [SERVER.md](SERVER.md) for the rest (assistant bridge, barcode lookups, tool limits).
The assistant bridge runs `claude`/`codex` on the host machine, so it is not
available inside the container unless you install those CLIs in the image.

Logs go to stdout; read them in the app's log view.

## 4. Pair the phones

Open a shell in the container (Apps → the app → Shell) and run:

```sh
/opt/batchwise/bin/batchwise-server pair --url http://nas.local:8484
```

On this NAS use the Tailscale address instead: `--url https://batchwise.your-tailnet.ts.net:8443`.

Scan the QR code in the app (Settings → Connect to server).

## The web app

The browser version of BatchWise is at **`https://batchwise.your-tailnet.ts.net:8443/app/`**
(or just `https://batchwise.your-tailnet.ts.net:8443`, which redirects there). It's
tailnet-only and runs from the container alone, with the PC off.

**`serve.json` needs no change for it.** The 8443 handler already proxies `/` to
`http://127.0.0.1:8484`, which includes `/app/` and the browser sign-in under
`/api/web/`. Nothing for the web app needs a 443 handler, so Funnel still
publishes only `/mcp` and the OAuth paths. `BATCHWISE_ALLOWED_HOSTS=batchwise.your-tailnet.ts.net`
already covers the browser, because the check ignores the port.

To sign a browser in, get a code in the container's shell:

```sh
/opt/batchwise/bin/batchwise-server pair --browser --person Thomas
```

Or approve the code shown under the sign-in page's QR with
`/opt/batchwise/bin/batchwise-server pair --approve <code>`. See
[SERVER.md](SERVER.md#the-web-app-browser).

## Moving a phone to the new server

In the app: Settings → Connect to server, then pair again with a new QR code from
the NAS (it replaces the old server address). To move existing data, stop the old
server, copy its whole data folder into the NAS dataset, and start the container.
Phones paired to the old address keep working only if the new server answers at
the same address and the copied `tokens.json` is kept; otherwise pair them again.

## Updating

Load the new image and restart the app. The data folder is untouched.
