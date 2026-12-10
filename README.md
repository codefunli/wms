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
