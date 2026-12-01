# Personal Library application (wiring) — documentation

Docker Compose wiring of the service, the UI and PostgreSQL, plus the scripts that operate the stack. Project-wide
commands are in the repository `CLAUDE.md`.

| Topic | Read when |
|---|---|
| [compose/topology.md](compose/topology.md) | Starting, stopping or changing the stack; ports, health checks, environment variables, the e2e stack and scripts |
| [compose/data-and-volumes.md](compose/data-and-volumes.md) | Locating the database on the host; checking that data survives container recreation; the cache volume; backups |
| [compose/recreation.md](compose/recreation.md) | Recreating containers, checking that a citation link survives recreation with an empty cache (`recreate.ps1 -WipeCache`, `-E2e`) |
| [compose/configuration.md](compose/configuration.md) | Changing API keys, the model profile or the prompts mount; why a vendor shows as unavailable |
| [testing/parallel-e2e.md](testing/parallel-e2e.md) | Running e2e from a worktree or in parallel; `-Instance`, ports and data directories; why `up.ps1` refuses off master |
| [testing/end-to-end-check.md](testing/end-to-end-check.md) | Running the requirements end-to-end check (stub or `-Live`), the sample books, the recreation between its phases, the documentation link check |
| [testing/requirements-traceability.md](testing/requirements-traceability.md) | Which test proves which requirement; what is partly met and why (the gaps) |
| [operations/folder-import.md](operations/folder-import.md) | Importing a folder tree of PDFs into the library (`import-folder.ps1`): usage, `-DryRun`, the manifest, reruns after an interrupt, collections per directory, cost |
