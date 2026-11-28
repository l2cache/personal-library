# Personal Library application (wiring) — documentation

Docker Compose wiring of the service, the UI and PostgreSQL, plus the scripts that operate the stack. Project-wide
commands are in the repository `CLAUDE.md`.

| Topic | Read when |
|---|---|
| [compose/topology.md](compose/topology.md) | Starting, stopping or changing the stack; ports, health checks, environment variables, the e2e stack and scripts |
| [compose/data-and-volumes.md](compose/data-and-volumes.md) | Locating the database on the host; checking that data survives container recreation; the cache volume; backups |