# Containers — design

See and manage Docker containers and compose projects on the computer from the phone. The UI follows the seven approved
mockups (`.rc/artifacts/ct-*`): Home section, Containers list, container detail (Logs / Info / Stats), New container sheet,
compose project, remove confirmation, Docker not running. The wire format is in `docs/protocol.md` ("Containers").

## Decisions given in the brief

- **Docker CLI, not the Engine socket.** The daemon runs `docker …` with JSON output (`ps --format '{{json .}}'`,
  `compose ls -a --format json`, `inspect`, `stats --no-stream --format '{{json .}}'`). No new npm dependency.
- **Strict validation** of every value the phone sends: container names `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`, image refs by a
  strict pattern, ports 1–65535, env names `^[A-Za-z_][A-Za-z0-9_]*$`. Env values travel in a temporary `--env-file` under the
  rc home folder (mode 0600, deleted in `finally`), never on the command line.
- **Docker state**: `not_installed` (ENOENT), `not_running` (client answers, server errors), `ok` with the server version.
  Feature `containers` is always listed; `containerList` reports the state.
- **New containers** bind to `127.0.0.1` unless "Reachable from other devices" is on, carry labels `rc.made=1` and
  `rc.project=<folder name>`. "Keep data" = named volume `<name>-data` at the template's data path. Templates live in the daemon:
  postgres:17, redis:7, mysql:8, mongo:8, custom image, compose file. Passwords come from `crypto.randomBytes`.
- **Jobs** for slow work (create with image pull): reply `{jobId}` at once, progress as events, 10-minute limit.
- **Log streams** (`docker logs -f --tail 200 -t`, `docker compose -p <name> logs -f --tail 100 --no-color`) pushed as
  `sessionId: null` events with a stream id. They stop on request, when the phone that asked disconnects, and after 10 minutes
  idle. At most 4 at once.
- **Shell** = an rc terminal in the home folder running `docker exec -it <id> sh -c 'command -v bash >/dev/null && exec bash || exec sh'`.
- **Secrets**: env values whose names contain PASSWORD, SECRET, TOKEN or KEY are masked in info; one request reveals one value.
- **Remove** needs `confirm` equal to the name; `deleteData` also removes the container's volumes, reporting (not failing on)
  volumes still in use. Compose Down never removes volumes.
- **Start Docker**: Linux → rc terminal running `sudo systemctl start docker`; macOS → `open -a Docker`; Windows → Docker Desktop.
- **Ask a session to fix it** is phone-side: a normal `newSession` in the compose project's folder with the error lines in the prompt.
- **No daemon polling**: the phone asks `containerList` when Home or the page shows and every ~5 s while the page is open;
  actions reply with the fresh list. Stats every 5 s only while the Stats tab is open.
- **Home** shows up to 3 running / recently used containers; hidden without the feature or when Docker isn't installed.
  The page is reached from Home ("See all"), not a new bottom tab. Every new UI is gated on `Machine.features ∋ containers`.

## Builder's calls

- **No shell for docker, on any OS.** `cliCommand` uses `shell: true` on Windows for npm `.cmd` shims; `docker` is a real
  executable, so the daemon spawns it directly (`shell: false`). An argument can then never be re-parsed by a shell, and paths
  with spaces work on Windows. Validation stays strict anyway.
- **One injectable runner.** `containers.ts` takes `{run, stream}` (run once and collect output; stream lines until stopped).
  Tests pass fakes; nothing in the tests calls real docker.
- **List = `docker ps -a` + one `docker inspect` of all ids** to add restart count, start / finish times and health (the
  mockups show "restarting (3×)" and "stopped 2 h ago"). Compose projects come from `docker compose ls -a`; their services are
  the containers carrying the compose labels. When the compose plugin is missing the list still works (`compose: false`).
- **CPU / memory are not in the list rows** (the list mockup shows them): `docker stats --no-stream` takes about a second, and
  the brief keeps stats to the open Stats tab. The rows show image, uptime and port instead.
- **Volume sizes** come from `docker system df -v` (≈1 s), cached for 60 s, shown in Stats and on the remove sheet.
- **Connect** (detail screen) opens an rc terminal with the database client inside the container (`psql`, `redis-cli`,
  `mysql`, `mongosh`), reading the user and password from the container's own environment (`$POSTGRES_USER` etc. inside a
  single-quoted `sh -c`), so no secret is on the host command line. Shown only for recognised database images.
- **Connection string** is built by the daemon from the image kind, the published port and the env; it is only returned by
  its own request (`containerConnection`), like a revealed secret, and never broadcast.
- **Template details**: user `app`, database `app` (postgres, mysql `MYSQL_DATABASE`), mongo root user `app`; restart policy
  `unless-stopped`; password = 18 random bytes as base64url (24 characters, URL-safe so it fits a connection string).
- **Dry run.** `containerCreate` with `dryRun: true` validates everything and returns the command built from the same
  plan as the real run, with env written as `-e NAME=value` (secrets as `••••••`; the real run passes env in the temporary
  `--env-file` instead). "Show the command rc will run" uses it, so the preview can't drift from what runs.
- **Compose log lines are named by service**: compose prefixes lines with the container name when the file sets
  `container_name`, so the daemon maps container names back to services.
- **Pull newer image** pulls only (job) and says whether a newer image arrived; it does not re-create the container (that
  would need to rebuild its whole configuration). Compose Pull is `docker compose pull`; Up afterwards uses the new images.
- **Every compose action is a job** (up and pull can take minutes; down and restart can take tens of seconds), using the
  project's own config files from `compose ls`. Container start / stop / restart are plain requests (2-minute limit).
- **Log events go only to the phone that opened the stream**, not to every phone. "Idle" means no output for 10 minutes;
  the phone shows that the stream stopped and can start it again. A fifth stream is refused with `conflict`.
- **Compose logs also use `-t`** so every line has a time, like single-container logs.
- **Problems on the compose screen**: a service that is restarting, unhealthy or exited with a non-zero code gets a warning
  card; `composeInfo` reads its last 20 log lines and keeps up to 3 error-looking ones (else the last 3).
- **Free port check** tries to listen on the port (0.0.0.0) and also checks ports published by containers; when taken it
  suggests the next free one.
- **Start Docker on WSL** (this machine): when Docker Desktop's Windows executable is reachable through `/mnt/c`, it is
  started directly; otherwise the Linux path (`sudo systemctl start docker` in a terminal).
- **Docker errors** reply `cli_error` with docker's first stderr line; requests made while Docker isn't usable reply
  `unsupported` with a readable message.

## Simplified UI (user's direction, replaces the Home section and the tabs above)

"Make everything simple and easy to use": three screens, no settings.

- **One entry point**: Settings → Computer → Containers (shown only with the feature). Home has no Containers section, so
  Home stays about sessions; Containers belongs to the computer, next to its tunnel.
- **List**: compose projects are rows in the same list as containers (a project's own containers aren't repeated); the
  All / Running / Stopped chips count rows. Docker not running / not installed is the list's empty state.
- **One detail screen** for a container and a compose project. Live logs fill it. A container shows Start/Stop, Restart,
  Shell; Connect, Copy connection string, Pull newer image and Remove are in ⋮. Info and stats are one folded "Details"
  section; stats are asked only while it is open. A project shows Up, Down, Restart (Pull in ⋮), its services as rows and a
  fix-it card per failing service.
- **New container**: template, name and port (all prefilled). "More options" folds project, keep data (on), reachable (off),
  env and data folder for custom images, and the command preview (the dry run is asked only while it shows). The password
  is still generated on the computer.
- **Remove** is a plain confirm dialog with "Also delete its data" (off). The phone sends the name as `confirm` itself.
- The protocol and daemon are unchanged.
