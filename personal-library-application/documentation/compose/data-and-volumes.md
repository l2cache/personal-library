# Data and volumes

Where durable data lives and what may be deleted.

## Database on the host

PostgreSQL data is a bind mount: `${PL_DATA_DIR:-../../personal-library-data}/postgres` on the host is
`/var/lib/postgresql` in the container (the PostgreSQL 18 image keeps the cluster in a versioned subdirectory below
it). With the default value, and `personal-library` checked out at `D:\projects\PERSONAL-LIBRARY\personal-library`,
the data is in `D:\projects\PERSONAL-LIBRARY\personal-library-data\postgres`, outside the repository.

The database is the only durable store of the application. Containers are disposable: `docker compose down` and
`docker compose up -d` (or `scripts\recreate.ps1`) keep all data. Removing the host directory deletes the library.
Backing the directory up is the owner's responsibility.

## Verifying that data survives recreation

```powershell
cd personal-library-application
docker compose exec postgres psql -U personal_library -d personal_library -c "CREATE TABLE IF NOT EXISTS marker(note text); INSERT INTO marker VALUES ('survives');"
docker compose down
docker compose up -d --wait
docker compose exec postgres psql -U personal_library -d personal_library -c "SELECT note FROM marker;"
docker compose exec postgres psql -U personal_library -d personal_library -c "DROP TABLE marker;"
```

## Cache volume

The named volume `pl-cache` is mounted into the service at `/var/cache/personal-library`. It is disposable: everything
in it can be rebuilt from the database. The service reads the location from `PL_CACHE_DIR` (set by its Docker image)
and stores materialised PDF copies there. Downloads never use it (they stream from the database), so deleting the
volume is harmless. The PDFs themselves are PostgreSQL large objects inside the bind-mounted data directory.
`scripts\recreate.ps1 -WipeCache` removes the volume together with the containers.

## Flyway and extensions

The service creates its schema and the extensions `vector`, `lo`, `pg_trgm`, `unaccent` through Flyway on startup, so
an empty data directory becomes a working database on first start.