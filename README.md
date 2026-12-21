# InventryPro

**Smarter Business. Greater Profit.** Multi-tenant business management for Nigerian traders: inventory, sales, purchasing and accounting.

> Work in progress. What runs today and what is still to be built is listed in [docs/BUILD_STATUS.md](docs/BUILD_STATUS.md).

## Run it locally

You need Docker Desktop. From this folder:

```bash
docker compose up -d --build
```

| What | Where |
|---|---|
| Web app | http://localhost:5173 |
| Platform admin | http://localhost:5173/admin |
| API | http://localhost:8080 |
| API documentation | http://localhost:8080/swagger-ui/index.html |
| Test emails (Mailpit) | http://localhost:8025 |
| MySQL 8.4 | localhost:3306, database `inventrypro` |

- **First platform sign-in:** `admin@inventrypro.local` with the temporary password in [.env.development](.env.development). You must choose a new password straight away.
- **Stop:** `docker compose down`. Your data is kept. Never add `-v` unless you mean to erase the database.

## Paystack and plans

Enter the Paystack keys in **Platform admin → Settings → Paystack**. Give a business free lifetime access from **Businesses → Change plan → Lifetime**. Both are explained in [docs/PAYMENTS_AND_PLANS.md](docs/PAYMENTS_AND_PLANS.md).

## Develop

| Part | Folder | Commands |
|---|---|---|
| API (Java 21, Spring Boot 3.5) | `apps/api` | `mvn test` (needs Docker for MySQL), `mvn package` |
| Web (React 19, Vite, Tailwind) | `apps/web` | `npm install`, `npm run dev`, `npm test`, `npm run lint`, `npm run build` |
| Database migrations (Flyway) | `database/migrations` | Applied automatically when the API starts |

`npm run dev` serves the web app on port 5173 and forwards `/api` to the API on port 8080. Stop the `web` container first (`docker compose stop web`), because it uses the same port.

Environment variables are described in [.env.example](.env.example).
