# WMS – Warehouse Management System

Spring Boot 3 (Java 21) backend, Next.js 15 frontend, PostgreSQL 16, Redis 7. UI in Vietnamese and English.
Design document: `docs/index.html` (generated; Markdown copy in `docs/WMS-Thiet-ke-he-thong.md`).

## Run locally

```bash
cp .env.example .env            # adjust ports and the initial admin password
docker compose up -d            # PostgreSQL + Redis
cd backend && mvn spring-boot:run   # http://localhost:${SERVER_PORT:-8080}, Swagger at /swagger-ui.html
cd web && npm install && npm run dev  # http://localhost:3000, proxies /api to API_URL
```

The backend reads `DB_*`, `REDIS_PORT`, `SERVER_PORT`, `WMS_JWT_SECRET`, `WMS_ADMIN_*` from the environment.
The frontend reads `API_URL` (put it in `web/.env.local`).
On an empty database the backend creates the `admin` account from `WMS_ADMIN_PASSWORD`.

## Run the whole system on Docker

Two backends behind nginx, with PostgreSQL, Redis and the web server (design doc 8.31):

```bash
cp .env.example .env            # set DB_PASSWORD, WMS_JWT_SECRET (32+ characters), WMS_ADMIN_PASSWORD
docker compose -f deploy/docker-compose.yml --env-file .env up -d --build
```

Open http://localhost:8000 (`HTTP_PORT`). Only nginx publishes a port. Every `docker compose -f deploy/...` command
needs `--env-file .env` (`ps`, `logs nginx`, `down`); `down` keeps the data volume. On a real host put HTTPS in front of nginx and
set `WMS_PUBLIC_URL`: the refresh cookie is `Secure` and Web Push needs HTTPS (browsers exempt only localhost).

## Checks

| Command | What it checks |
|---|---|
| `cd backend && mvn test` | Integration tests on embedded PostgreSQL 16 (no Docker): Flyway migrations, entity/schema validation, auth, localized errors |
| `cd web && npm run lint && npm run build` | Lint, types, production build |
| `cd web && npm run i18n:check` | `messages/vi.json` and `messages/en.json` have the same keys |

## Generated code

The table schema in `gen/page.html` is the single source for the ERD, the DDL and the Java model.
After changing it, run from the repository root:

```bash
cd gen && npm install && cd ..   # once
node gen/build.js                # design doc + docs/V1__init_schema.sql
node gen/entities.js             # JPA entities, enums, repositories
node gen/messages.js             # backend message bundles (enum labels, errors)
```

Copy schema changes into a **new** Flyway migration (`V3__...sql`); never edit an applied one.
