# Parallel end-to-end runs

Several checkouts (git worktrees) can run end-to-end specs at the same time without sharing ports, containers or data.

## Code locations

- `scripts/e2e.ps1` (`-Instance`, `-HttpPort`, `-PostgresPort`, `-KeepRunning`).
- `scripts/common.ps1` - `Get-DataRoot`, `Get-InstancePorts`, `Get-GitBranch`, `Assert-RealStackAllowed`.
- `compose.e2e.yaml` - reads `PL_E2E_DATA_DIR`, `PL_E2E_HTTP_PORT`, `PL_E2E_POSTGRES_PORT`.

The specs themselves follow the data conventions in
[the UI e2e topic](../../../personal-library-ui/documentation/testing/e2e.md): own data per spec, and checks that need
an empty library live in the `fresh-database` project, which runs first. Every instance starts from a wiped database,
so that holds in each instance independently.

## Instances

| Run | Compose project | UI port | PostgreSQL port | Data directory |
|---|---|---|---|---|
| `e2e.ps1` on `master` | `pl-e2e` | 18080 | 55433 | `personal-library-data\e2e` |
| `e2e.ps1 -Instance <name>` | `pl-e2e-<name>` | by name | by name | `personal-library-data\e2e-instances\<name>\e2e` |

- On a branch named `step-*` the instance defaults to the branch name.
- Ports: `step-NN` uses 18100 + NN*10 and 55500 + NN*10, and `step-NNb` adds 5. Other names get a stable slot from a
  hash of the name (18400 and 55800 upward); `-HttpPort` / `-PostgresPort` override on a collision.
- The data root is found from the **main** checkout through `git rev-parse --path-format=absolute --git-common-dir`, so
  every worktree writes to the same `personal-library-data`, not next to itself.
- A run deletes its e2e data directory first. The script refuses to delete a directory whose last segment is not `e2e`.
- `e2e.ps1` restores `PL_E2E_*`, `PL_BASE_URL` and `Path` when it ends, also when it fails early (for example on the Node check). Reason: a second run in the same shell would otherwise inherit the first run's ports and data directory.
- After stopping its own previous stack the script checks that the UI and PostgreSQL ports are free and fails with a message naming them if not. Two instance names can hash to the same slot; pass `-HttpPort` and `-PostgresPort` for one of them.

## The real stack belongs to master

`up.ps1` and `recreate.ps1` refuse to run on any branch other than `master` unless `-AllowNonMaster` is passed, and
even then refuse when the data directory (`PL_DATA_DIR`, default `personal-library-data` next to the main checkout)
is the owner's real one. Reason: the real stack uses the owner's database, and a worktree would migrate it with
unmerged migrations and replace the owner's containers. A worktree uses `e2e.ps1 -Instance` (with `-KeepRunning` for a dev stack) instead.

## Pitfalls

- Flyway versions are `V<step>0_<n>` so two worktrees never add the same version; see the service build topic.
- Never tear down a compose project you did not start; check `docker ps` for the project name first.
