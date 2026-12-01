# Compose topology

Services, ports, health checks and the scripts that operate them.

## Code locations

- `compose.yaml` - the stack (project name `personal-library`).
- `compose.e2e.yaml` - overlay for end-to-end runs (project name `pl-e2e`).
- `.env.example` - every variable; copy to `.env` (git-ignored) to override defaults.
- `scripts/up.ps1`, `scripts/recreate.ps1`, `scripts/e2e.ps1`.

## Services

| Service | Image | Reachable at | Healthy when |
|---|---|---|---|
| `postgres` | `pgvector/pgvector:0.8.7-pg18` | `127.0.0.1:55432` (host), `postgres:5432` (network) | `pg_isready` succeeds |
| `service` | built from `../personal-library-service` | `service:8081` (network only) | `/actuator/health/readiness` returns 200 |
| `ui` | built from `../personal-library-ui` (nginx) | `http://localhost:8080` (bound to `PL_HTTP_BIND`, default `127.0.0.1`) | nginx answers on `/` |

`service` starts after `postgres` is healthy and `ui` after `service` is healthy. nginx proxies `/api/` and `/v3/` to
the service, so the browser only talks to the UI port. There is no authentication. PostgreSQL is always bound to
`127.0.0.1`. The UI is bound to `PL_HTTP_BIND`: `127.0.0.1` keeps it on this computer, `0.0.0.0` opens it to the
local network, where everyone can then read, change and delete the library and run model calls on the configured keys.
`up.ps1` prints the local-network addresses when the UI is not bound to `127.0.0.1`. The e2e overlay always binds to
`127.0.0.1`. On Windows the firewall must allow inbound TCP on the UI port for other devices to connect.

## Environment variables

| Variable | Default | Effect |
|---|---|---|
| `PL_HTTP_BIND` | `127.0.0.1` | Host address the UI port is bound to; `0.0.0.0` for the local network |
| `PL_HTTP_PORT` | `8080` | Host port of the UI |
| `PL_POSTGRES_PORT` | `55432` | Host port of PostgreSQL (development access) |
| `PL_DATA_DIR` | `../../personal-library-data` | Host directory that holds `postgres/` (see data-and-volumes) |
| `POSTGRES_PASSWORD` | `personal_library` | Database password (shared by `postgres` and `service`) |
| `PL_MODEL_PROFILE` | `default` | Passed to the service as `SPRING_PROFILES_ACTIVE`; `stub` runs offline |
| `PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`, `PL_TYPESAFE_API_KEY` | empty | Passed to the service under the same names, see [configuration.md](configuration.md) |
| `PL_SERVICE_MEMORY` | `1g` | Memory limit of the service container; the JVM heap is half of it |
| `PL_SERVICE_CPUS` | `0` (no limit) | CPU limit of the service container |
| `PL_WORKERS` | `2` | Processing worker threads (`personal-library.processing.workers`): stages of different books that run at once. More workers need more memory (a stage can hold a large book) and a larger pool, and send more model calls at once (vendor rate limits) |
| `PL_DB_POOL_SIZE` | `10` | Database connection pool of the service; keep it well above `PL_WORKERS`, requests need connections too |
| `PL_PROMPTS_DIR` | `/app/prompts` | Set by compose; the prompts directory mounted read-only from the service sources |
| `PL_E2E_DATA_DIR`, `PL_E2E_HTTP_PORT`, `PL_E2E_POSTGRES_PORT` | `../../personal-library-data/e2e`, `18080`, `55433` | Data directory and ports of the e2e stack |

The owner keeps the API keys at Windows user scope; a shell started before they were added does not have them.
`scripts/common.ps1` (`Import-UserScopeVariables`, used by `up.ps1` and `recreate.ps1`) copies a missing process
variable from user scope via `[Environment]::GetEnvironmentVariable(name, 'User')`. Values are never printed.

## Scripts (PowerShell, run from `personal-library-application`)

| Script | Does |
|---|---|
| `.\scripts\up.ps1 [-AllowNonMaster]` | Refuses off `master`; loads missing key variables from user scope, `docker compose up -d --build --wait`, prints the status and the URL |
| `.\scripts\recreate.ps1 [-WipeCache] [-AllowNonMaster]` | Refuses off `master`; `docker compose down` (with `-WipeCache` also removes the `pl-cache` volume), then up again; the database is kept |
| `.\scripts\e2e.ps1 [-NodeHome <dir>] [-KeepRunning] [-Instance <name>] [-Scenario requirements [-Live] [-TimeoutMinutes n]]` | Stops any previous e2e stack, deletes the e2e data directory (only a directory named `e2e` is ever deleted), starts the e2e stack, installs Chromium if needed, runs the Playwright specs from `personal-library-ui/e2e`, tears the stack down |

## End-to-end stack

`compose.e2e.yaml` is layered over `compose.yaml` (`docker compose -f compose.yaml -f compose.e2e.yaml ...`). It uses
the project name `pl-e2e`, its own data directory (`PL_E2E_DATA_DIR`, default `../../personal-library-data/e2e`), UI
port `18080` (`PL_E2E_HTTP_PORT`), PostgreSQL port `55433` and, by default, the `stub` profile (no keys, offline), so it never touches the real
library. Only `e2e.ps1 -Scenario requirements -Live` runs the e2e stack on the `default` profile with real keys. The overlay also sets the stub vendor's batch latency to 12 s and a 1-second batch poll so that `batch-indexing.spec.ts` can see a pending batch (`PERSONALLIBRARY_MODELS_STUB_BATCHLATENCY`, `PERSONALLIBRARY_MODELS_BATCH_*`). Every `e2e.ps1` run starts from an empty e2e database. `e2e.ps1` sets `PL_BASE_URL` for Playwright accordingly and requires Node 26.13.1 (see the UI toolchain
documentation). Parallel instances: [../testing/parallel-e2e.md](../testing/parallel-e2e.md). The overlay reads `PL_E2E_PROFILE` (default `stub`), `PL_E2E_BATCH_LATENCY` (12s) and `PL_E2E_BATCH_POLL`, `PL_E2E_BATCH_MINPOLL`, `PL_E2E_BATCH_MAXPOLL` (1s, 1s, 2s), which the requirements scenario sets; see [../testing/end-to-end-check.md](../testing/end-to-end-check.md).

## Pitfalls

- `docker compose up --wait` returns only when all services are healthy; the first build downloads the Gradle and npm
  dependencies and takes minutes.
- Changing `POSTGRES_PASSWORD` after the first start has no effect on an existing data directory; the password is fixed
  when the directory is initialised.