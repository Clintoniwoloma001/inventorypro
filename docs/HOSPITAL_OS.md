# Hospital OS

The second product on the InventryPro platform. Business OS is at `/app`, Hospital OS at `/hospital`; both use the same API, database, sign-in, Super Admin portal, stock ledger, books, files and notifications. A hospital is a tenant whose `tenants.product` is `HOSPITAL`.

**State on 23 December 2026: released.** Migration V19 is live, so it must not be edited. [Releasing](#releasing) has the order used and how to go back.

## Where things are

| Part | Code | Screens |
|---|---|---|
| Staff, departments, shifts, leave | `hospital/` | `/hospital/staff`, `/shifts`, `/leave` |
| Attendance, attendance areas (geofence) | `hospital/`, `components/geofence/` | `/hospital/attendance`, `/geofence` |
| Patients and dispensing | `hospital/` | `/hospital/patients`, `/dispensing` |
| Receipts from suppliers and stores | `hospital/Receipt*`, `purchasing/GoodsReceived` | `/hospital/receipts` |
| Requisitions, quotations, expenses, approval workflows | `hospital/` | `/hospital/procurement`, `/expenses`, `/approvals`, `/settings/procurement-approvals` |
| Daily report | `daily/` | `/hospital/daily-report`, `/app/daily-report` |
| Audit alerts | `audit/AuditAlerts` | notifications |
| Branding | `branding/` | `/hospital/settings`, `/admin/branding` |
| Super Admin | `platform/HospitalAdmin*`, `platform/DemoHospital` | `/admin/hospitals`, `/admin/hospitals/new`, `/admin/hospitals/areas`, `/admin/hospitals/demo` |
| Tables | `database/migrations/V19__hospital_os.sql` | |

## Rules worth knowing

- **Attendance** is decided by the server from the position sent: inside an active area, accurate enough, not already clocked in. It needs a connection; nothing is recorded offline. A phone can be made to report a false position, so unusual entries should still be looked at.
- **Attendance areas** are set by typing, tapping the map or "Use my current location", which then asks for the radius (10 to 5,000 m). The walk test shows live where the area starts and stops and records no attendance.
- **Dispensing** is tied to a patient (number and name). The same drug before its refill date needs a reason and its own permission, and the owner is alerted. Records can't be edited or deleted, by the application or by SQL (database triggers); a mistake is corrected by a return, which is a new record.
- **Receipts:** goods from a supplier or a store are confirmed by somebody on the receiving side. A shortage raises an alert. Unconfirmed receipts are reminded once.
- **Approval workflows** are versioned. Requests under way keep the version they started with. Nobody approves their own request.
- **Email** never names patients or drugs given to them. Demo hospitals send no email.
- **Tenant separation** is enforced in the API (`TenantDb`, `@Can`). Row-level security is enabled on every table with a `tenant_id` as a second wall against other database roles; the API connects as the tables' owner, which the policies do not restrict.

## Two apps, two sign-ins

- InventryPro and Hospital OS install as separate apps. Each manifest claims only its own pages (`/app` and `/hospital`). If one claims the whole site, Chrome stops offering the other once the first is installed. `/hospital` is served by `hospital.html`, which the build makes from `index.html` (`vite.config.ts`).
- Sign-in pages are `/app/login` and `/hospital/login`, inside each app; `/login` still works. "Switch" opens the product chooser (`pages/public/ProductSwitch.tsx`).
- On Android and computers both apps share one browser session, so signing in to one signs out of the other. Opening the other app asks which to use.

## Plans

Starter, Professional and Enterprise are sold; prices are in the database and edited under Admin, Plans. The seeded prices (₦75,000, ₦180,000 and ₦400,000 a month) are starting values for the owner to confirm.

**Hospital Lifetime** (`HOSPITAL_LIFETIME`) is never sold online. The Hospital OS page shows it as "Price is based on discussion", with a button to the request form; it is missing from the hospital's own subscription page. Only a SUPER_ADMIN can give it, in the hospital wizard or under the hospital's Subscription tab. InventryPro BILLING staff are refused by the API (`SUPER_ADMIN_ONLY`). A hospital on it has every module, no limits and no Subscription menu.

When a plan expires, data stays and exports keep working.

## Demo hospital

1. Sign in at `/admin` as a SUPER_ADMIN and open **Hospital OS, Demo hospital**.
2. Choose a password and create the demo. The page lists the sign-in address of each role (`owner@demo-hospital.example`, `admin@`, `hr@`, `pharmacy@`, `store@` and others).
3. Sign in at `/hospital/login`. A "Demo hospital" banner shows on every page.

**Reset** on the same page rebuilds it. All people and figures are invented, it is left out of revenue and growth, and no password is stored in the repository.

## Emails and scheduled work

Jobs run only while the API is up, and it sleeps after about 5 minutes without visitors. `vercel.json` in the repository root has four daily calls (07:02, 13:02, 18:02 and 21:02 Lagos time) that wake it; Vercel's free plan may run them up to an hour late. A report that is due is sent when the API next wakes, once per day. "Send now" works at any time.

Business OS has the daily report too, switched off until a business turns it on.

## Releasing

Do this in order; the web app needs the new API.

1. Take a database backup in Supabase.
2. From this branch: `bash deploy/scripts/vercel-api-setup.sh --deploy`. The API applies V19 when it starts. No new environment variables are needed.
3. Check `https://inventoryproone-api.vercel.app/api/public/info` and sign in to an existing business.
4. Merge the branch into `main` and push; Vercel builds the web app.
5. Check `/`, `/app`, `/hospital`, `/hospital/login` and `/admin`, then create the demo hospital.

**Going back:** redeploy the previous API and web versions in Vercel. V19 only adds, and the previous API was tried against a database upgraded to V19 and worked. Leave V19 in place.

**Do not deploy an API preview** with the production settings: it would connect to the live database and run V19 on it.

## Known limits

- The currency is naira.
- An email address belongs to one organisation, so an owner of two hospitals needs two addresses.
- Not tried on real devices: GPS on a phone, installing the app, push notifications.
- Not checked against live services: Brevo delivery of the new emails, and Paystack for hospital plans.
