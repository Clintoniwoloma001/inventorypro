# InventryPro

**Smarter Business. Greater Profit.** Multi-tenant business management for Nigerian traders: inventory, sales, purchasing and accounting.

> **Picking this up? Start with [docs/HANDOVER.md](docs/HANDOVER.md):** what is live, how to deploy, what is left.
>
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
| PostgreSQL 17 | localhost:5432, database `inventrypro`, schema `inventrypro` |

- **First platform sign-in:** `admin@inventorypro.com` with the development password in [.env.development](.env.development). You must choose a new password straight away.
- **Stop:** `docker compose down`. Your data is kept. Never add `-v` unless you mean to erase the database.

## Paystack and plans

Enter the Paystack keys in **Platform admin → Settings → Paystack**. Give a business free lifetime access from **Businesses → Change plan → Lifetime**. Both are explained in [docs/PAYMENTS_AND_PLANS.md](docs/PAYMENTS_AND_PLANS.md).

## Develop

| Part | Folder | Commands |
|---|---|---|
| API (Java 21, Spring Boot 3.5) | `apps/api` | `mvn test` (needs Docker for PostgreSQL), `mvn package` |
| Web (React 19, Vite, Tailwind) | `apps/web` | `npm install`, `npm run dev`, `npm test`, `npm run lint`, `npm run build` |
| Database migrations (Flyway) | `database/migrations` | Applied automatically when the API starts |

`npm run dev` serves the web app on port 5173 and forwards `/api` to the API on port 8080. Stop the `web` container first (`docker compose stop web`), because it uses the same port.

Environment variables are described in [.env.example](.env.example).

## Hosting: GitHub, Vercel and Supabase

| Part | Where | How it is set up |
|---|---|---|
| Web app | Vercel project `inventorypro` (Root Directory `apps/web`), https://inventoryproone.vercel.app | Builds on every push. [apps/web/vercel.json](apps/web/vercel.json) serves the app's pages and forwards `/api/*` to the API project, so the browser only ever talks to one address. |
| API | Vercel project `inventoryproone-api` (Root Directory: the repository root), a container built from [Dockerfile.vercel](Dockerfile.vercel) | `bash deploy/scripts/vercel-api-setup.sh` creates it, sets its variables (it asks for the database and admin passwords) and deploys. Run it again with `--deploy` after API changes. |
| Database | Supabase project `vwdfqcogshzpwsjujmjb` (eu-west-1) | Tables are in the `inventrypro` schema, created by the API's Flyway migrations at start-up through the Session pooler. |

On Vercel the API stops after 5 minutes without traffic and starts again (about 10 seconds) on the next request; background jobs (reminders, bulk WhatsApp messages) run only while it is up. Uploaded files are kept in the database (`STORAGE_PROVIDER=database`), because the disk does not survive a restart; `bash deploy/scripts/connect-services.sh` connects Supabase Storage for files and Brevo for email.

## WhatsApp

Businesses message customers from **WhatsApp** in the menu, or from a customer's page. Two free ways to send, chosen under WhatsApp → Setup:

- **Click to chat** (default, no setup): each message opens in WhatsApp on the user's device with the text filled in.
- **A free self-hosted gateway**, [WAHA](https://waha.devlike.pro) or [Evolution API](https://doc.evolution-api.com): bulk messages are sent automatically from the business's own WhatsApp number, one every few seconds. The gateway runs on the business's own server (not on Vercel) at a public https address.

These gateways are community projects, not WhatsApp's official Business API; numbers that send unwanted bulk messages can be banned.
