# Docker

```bash
cp .env.example .env                 # then change the three passwords
docker compose up -d --build --wait  # start, or update after a code change
docker compose ps                    # both services should be "healthy"
docker compose logs -f engine        # follow the log
docker compose stop                  # stop, keep containers and data
docker compose down                  # remove containers, keep data
```

`docker compose down -v` also deletes the database volume **and all payments in it**.

## Services

| Service | Image | Port on your machine | Healthy when |
|---|---|---|---|
| `postgres` | `postgres:16` | `127.0.0.1:5432` | Roles exist and TCP connections work |
| `engine` | Built from `2-settlement-engine/Dockerfile` | `127.0.0.1:8080` | Migrated, started, and the database answers |

The engine starts after PostgreSQL is healthy. If the database disappears later, readiness turns red and requests get `503`. Both recover without a restart.

## Engine image

- Two stages: Maven and the JDK build the jar; the final image has only the Java 21 runtime and the jar.
- Tests do not run during the build. Run `./mvnw verify` for them.
- User `10001`, read-only file system, writable `/tmp` in memory, no Linux capabilities, no privilege escalation.
- `docker compose stop` sends `SIGTERM`. The engine finishes running requests first; Compose waits up to 30 seconds.

Passwords are environment variables of the containers. Anyone who can use Docker on your machine can read them. That is acceptable for a local laboratory only.

## Newer base images

`postgres:16` and `eclipse-temurin:21` receive security updates under the same name. To fetch them:

```bash
docker compose build --pull engine
docker compose pull postgres
docker compose up -d --wait
```

## Passwords after the first start

PostgreSQL stores the role passwords when the volume is created. Changing `.env` later does not change them. See [troubleshooting](troubleshooting.md).
