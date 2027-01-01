# Handover: start here

For whoever picks this project up next, person or coding agent. Last updated 1 January 2027.
No passwords or keys belong in this file or anywhere in the repository: **the GitHub repository is public.**

## What this is

InventryPro is a multi-tenant business app for Nigerian traders: stock, sales, purchasing, accounting, WhatsApp messages and online orders. Each business (tenant) sees only its own data. InventryPro's own staff use the platform admin at `/admin`.

| Part | Where |
|---|---|
| API: Java 21, Spring Boot 3.5 | `apps/api` |
| Web: React 19, Vite, Tailwind | `apps/web` |
| Database migrations (Flyway, PostgreSQL) | `database/migrations` (V1 to V24). `database/migrations/postgresql` is an older copy that nothing uses. |
| Deployment scripts | `deploy/scripts` |
| Hospital OS, the second product: released 23 December 2026 | [HOSPITAL_OS.md](HOSPITAL_OS.md) |
| How the owner uses stock, audits and greetings | [OWNER_GUIDE_STOCK_AND_GREETINGS.md](OWNER_GUIDE_STOCK_AND_GREETINGS.md) |
| Older, detailed notes | [BUILD_STATUS.md](BUILD_STATUS.md) (12 December; it still says MySQL, but the project now uses PostgreSQL), [PAYMENTS_AND_PLANS.md](PAYMENTS_AND_PLANS.md) |

## What is live

| Part | Address / name | How it updates |
|---|---|---|
| Web | https://inventoryproone.vercel.app (Vercel project `inventorypro`, root `apps/web`) | Every push to `main` |
| API | https://inventoryproone-api.vercel.app (Vercel project `inventoryproone-api`, container from `Dockerfile.vercel`) | **Only** when someone runs `bash deploy/scripts/vercel-api-setup.sh --deploy` |
| Database | Supabase project `vwdfqcogshzpwsjujmjb`, schema `inventrypro` (not `public`) | The API applies new migrations when it starts |

- The browser only talks to the web address; `apps/web/vercel.json` forwards `/api/*` to the API.
- Platform admin sign-in: `/admin/login` as `admin@inventorypro.com`. The owner chose the password; ask them.
- Deploy the API **before** pushing web code that needs new endpoints.
- The API stops after about 5 minutes without visitors and takes 10 to 15 seconds to start again. Scheduled jobs (email, alerts, bulk WhatsApp) run only while it is up.
- Supabase's Session pooler allows 15 connections in total and each API copy may use 5, so a deployment can briefly fill it (`EMAXCONNSESSION` in the logs). Startup retries for about 30 seconds and idle connections are released after 30 seconds.
- Vercel refuses request bodies over 4.5 MB, so the web app limits uploads to 4 MB.

### Scripts

| Command | What it does |
|---|---|
| `bash deploy/scripts/vercel-api-setup.sh --deploy` | Deploys the API from this folder |
| `bash deploy/scripts/vercel-api-setup.sh` | Sets the API's settings (asks for missing passwords), then deploys |
| `ASK_DB_PASSWORD=1` or `ASK_ADMIN_PASSWORD=1` before that command | Asks again for that password |
| `bash deploy/scripts/connect-services.sh [storage\|email]` | Connects Supabase Storage and Brevo: checks the keys, saves them in Vercel, redeploys |

Do not change `vercel.json` or run git merges while one of these is running; the Vercel CLI reads that file at every step.

## Status of the services

| Service | Status |
|---|---|
| Uploaded files | Supabase Storage, private bucket `inventrypro-files`, through its S3 address (`STORAGE_PROVIDER=s3` in Vercel, which overrides the `database` default in `Dockerfile.vercel`). Files saved earlier in the table `stored_file_contents` are still read from there. Connected 22 December 2026. |
| Email (Brevo) | Connected 22 December 2026: `smtp-relay.brevo.com`, port 2525 (587 is blocked on the owner's network). Mail comes from a Gmail address, which can land in spam; a sender on an own domain, verified in Brevo, is better (`connect-services.sh email` changes it). Mail waits in `email_outbox` and is sent while the API is up. |
| WhatsApp | Click-to-chat needs no setup. Automatic bulk sending needs the business's own WAHA or Evolution API gateway. No real message has been sent through a gateway yet. |
| Paystack | Keys are entered in Platform admin, Settings. Not checked on the live site. |

To see what is set: `vercel env ls production --scope imaginr --project inventoryproone-api`.

## Built in December 2026

| Feature | Main code |
|---|---|
| WhatsApp messages, single and bulk | `whatsapp/`, `pages/app/WhatsApp.tsx`, V15 |
| Ordering from WhatsApp messages | `orders/`, `pages/public/Shop.tsx`, `pages/app/OnlineOrders.tsx`, V17 |
| Import products or stock (CSV, Word, Excel, PDF, pasted text) | `imports/`, `components/ImportDialog.tsx` |
| Admin: all records and audit trail of a business | `platform/TenantDataService`, `pages/admin/TenantRecords.tsx` |
| Admin: delete a business for good | `platform/TenantEraser`, V16 |
| Admin: a business's letterhead and stock upload | `platform/TenantBrandingController`, `imports/ProductImportController`, buttons in `pages/admin/Tenants.tsx` |
| Stock sheet: quantities and re-order levels for shop and warehouse together (January 2027) | `inventory/StockSetupService`, `pages/app/StockSheet.tsx` |
| Stock counts (audits) of a shop or warehouse (January 2027) | `inventory/StocktakeService`, `pages/app/StockCounts.tsx`, tables `stocktakes` from V4, V21 |
| Birthday and seasonal WhatsApp greetings (January 2027) | `whatsapp/Greeting`, `GreetingService`, `pages/app/Greetings.tsx`, V21 |
| Hospital OS: staff import and accounts, recruitment, booking link (January 2027) | `hospital/transfer/StaffImportService`, `hospital/recruitment/`, `pages/hospital/recruitment/`, `pages/public/Jobs.tsx`, `clinical/ShareBooking.tsx`, V25. See [HOSPITAL_OS.md](HOSPITAL_OS.md) |
| Hospital OS: old bills, stock lists and files from another system (January 2027) | `hospital/transfer/OldSystemService`, `pages/hospital/OldSystem.tsx`, V26. |
| Letterhead fitting | `documents/LetterheadImages.clearSpace`, `DocumentService.fit` |

**How an online order works:** staff add products to a message; the customer opens `/shop/{token}`, orders, sees the owner's bank account, pays and uploads a screenshot (`AWAITING_PAYMENT` → `PAYMENT_SENT`); the owner and shop are notified; staff check the bank and confirm (`CONFIRMED`, which records the sale and takes the stock) and then mark it `DELIVERED`. A screenshot is not proof of payment, so nothing reaches stock or the books before staff confirm.

**How letterheads fit:** the largest empty stretch of the image is found, and documents print inside it; margins set by hand apply only where they are deeper. Transparent images are measured as they print, on white. Narrow receipts use the header only. If the file is missing, documents print without it.

**How prices work at a sale:** each line sells at the selling price or at a price the seller types ("Other price"), and that price prints on the receipt or invoice. It needs `sales.negotiate`, which owners, administrators, managers, sales staff and cashiers have by default; a product's lowest price, if set, still applies. A selling price of 0 means "not set yet": the server refuses the sale until a price is typed (`PRICE_REQUIRED`), and the product cannot be offered online. If stock was entered without a cost, the sale uses the product's cost price, or the cost typed at the sale, and posts it against opening balance equity, so stock values and the books still agree.

**Prices added later:** `SoldCost` is the one rule for profit in every report. The cost and selling price recorded at the sale win; where none was recorded, the product's price today is used, so older sales show their real profit or loss. Nothing is written back, so the accounts (profit and loss, ledger) keep the cost recorded on the day. Reports > "Sold for, against cost and selling price" compares the three (`PricingReport`), for people who may see costs only.

**Warehouse list:** every active stock product is listed in every warehouse, read straight from the product list, so new products appear there by themselves. One the warehouse has never held shows as "Not stocked yet" and raises no alert until it has stock or a re-order level.

**How stock corrections post:** `StockCorrections` is used by the stock sheet and by counts. The first stock a store holds of a product is opening stock at its cost price (against opening balance equity); later differences are `CORRECTION` adjustments (stock gain or loss). The sheet sends the quantity the person saw, and the server refuses it if stock has moved since. A count stores the record at the moment each product was counted and posts only the difference.

**How greetings go out:** a job looks every 5 minutes for businesses with a greeting turned on. From the chosen hour (07:00, 13:00 or 18:00, when `vercel.json` wakes the server) until 21:00 local time, each greeting creates one bulk message (`whatsapp_greeting_runs` stops a second). Gateways send it; click to chat waits for staff, who are notified. While a gateway message is being sent, `KeepAwake` visits the public address every minute so the server is not stopped halfway.

**Migration order:** `flyway.out-of-order` is on because V21 went live before Hospital OS's V20, V22 and V23.

## Rules to keep

- Every tenant query contains `:tenantId` and goes through `TenantDb`; outside a signed-in session use `TenantContext.callAs` or `ActingFor`.
- Every controller method needs `@Can`, `@TenantUser`, `@PlatformRole` or `@PublicEndpoint`, or the API will not start.
- With nobody signed in, permission checks treat the caller as the system. Public endpoints must therefore select only what a customer may see, never cost prices or stock figures.
- Stock changes only through `StockLedger`, and accounts only through `PostingService`.
- Never edit a migration that is live; add the next number. A new tenant table needs a `tenant_id` column (deleting a business relies on it) and deferrable foreign keys.
- Changing `APP_ENCRYPTION_KEY` makes saved gateway keys unreadable; changing `APP_JWT_SECRET` signs everyone out.

## Working on it

```bash
docker compose up -d --build
```

- API tests: `cd apps/api && mvn test` (needs Docker). Web: `npm test`, `npm run lint`, `npx tsc -b --noEmit`, `npm run build` in `apps/web`.
- Test logins for the local app are in `.env.development`. They are not live passwords.

## Known gaps and next steps

0. Hospital OS: create the demo hospital, confirm the plan prices, and try attendance on real phones. See [HOSPITAL_OS.md](HOSPITAL_OS.md#known-limits).
1. On the live site, check a password-reset email, an order notification, and that an uploaded letterhead appears in the storage bucket. Move email to a sender on the owner's own domain.
2. Re-upload any letterhead added to the live site before the API deployment of 22 December 2026, 14:46 Lagos time; those files were on a disk that restarts wipe.
3. Products have no photos yet (`products.image_file_id` exists but is unused).
4. Products tracked by serial or batch number cannot be ordered online.
5. The GitHub repository is public. Making it private is worth considering.
6. The database password was once shared in a chat. Reset it in Supabase, then run the setup script with `ASK_DB_PASSWORD=1`.
7. The live login page logged "An unknown error occurred when fetching the script" once in a test browser. The page and `/sw.js` both load; the cause is not known.
