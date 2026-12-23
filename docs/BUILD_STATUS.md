# InventryPro build status

Last updated 12 December 2026. **Newer work, hosting and next steps are in [HANDOVER.md](HANDOVER.md); Hospital OS is in [HOSPITAL_OS.md](HOSPITAL_OS.md).** The database is now PostgreSQL; read "MySQL" below as history.

The application **runs**: `docker compose up -d --build` starts MySQL 8.4, the API, the web app and a mail catcher. Working today:

- the SaaS shell: self-service sign-up, sign-in, subscriptions with Paystack, the Lifetime plan and the platform admin portal;
- the business modules: dashboard, POS with barcode scanning and printable receipts, sales and invoices, customers, inventory with barcode labels, stock, purchasing with re-ordering, suppliers, accounting, and in-app alerts and notifications;
- staff, roles and branches; the activity log; reports per branch and per person; tills with cash-ups; theft and cash alerts to the owner;
- bargaining at the till and split payments; the owner's warehouse, sending goods to shops and shops confirming receipt; re-ordering three ways; top customers and best-selling items.

## Working and tested

### Paystack, configured from the admin panel

See [PAYMENTS_AND_PLANS.md](PAYMENTS_AND_PLANS.md).

- Keys are stored encrypted in `payment_gateway_settings` (migration V9) and take effect without a restart.
- Before saving, the key is checked with Paystack; a rejected key saves nothing.
- Test and live modes are both supported.
- Webhooks are verified by signature and then confirmed with Paystack.

### Lifetime plan

- Granted only by administrators, never sold, never billed, never expires.
- Admins can create a business directly on Lifetime, or move a business on or off it (moving off gives grace days).

### Platform admin portal

API under `/api/platform`; screens under `/admin`. Covers:

- sign-in, with a forced password change on first use;
- dashboard (MRR/ARR, churn, live vs test revenue);
- businesses: list, detail, create, suspend/reactivate, change plan;
- plans editor, payments and webhook log, platform settings;
- staff accounts with roles (SUPER_ADMIN / BILLING / SUPPORT), audit log.

### Business web app: shell

- Landing page with pricing, sign-up, sign-in, password reset/invitation and email confirmation.
- Subscription page: checkout, pay invoice, auto-renew, cancel/resume, invoices and payments.
- Payment return page, which confirms with the server and never trusts the redirect.
- Development-only sandbox payment page.

### Business modules (API and screens)

Migration V10 adds the OPENING adjustment reason, `products.preferred_supplier_id` and `manual_journals`. Screens live in `apps/web/src/pages/app/`; menu items show only with the matching permission.

- **Dashboard** (`/app`): today's and this month's sales (gross profit with `dashboard.financial`), 14-day chart, receivables, payables, stock, cash, recent sales, best sellers, live alerts.
- **POS** (`/app/pos`): scan with a USB/Bluetooth scanner (keyboard wedge, works anywhere on the page), the scan box, or the phone/laptop camera (BarcodeDetector). A scan adds the item, or adds 1 to its quantity. Quantity, price (with `sales.price_override`) and discount can be edited; the total updates. Cash, transfer, card or on account, with tendered cash and change. Checkout shows the receipt, printable on 80 mm paper, or as an A4 invoice. The cart survives a reload.
- **Sales** (`/app/sales`): list and filters; credit invoices with due dates and optional part-payment; detail page with receipt/invoice printing, record payment, cancel.
- **Customers / Suppliers**: lists, balances, credit limits and terms, statements of open items, receive payment / pay supplier.
- **Inventory** (`/app/inventory`): products and categories. Every product gets a barcode: an EAN-13 in the 200 range is generated if none is entered; "Fill missing barcodes" covers older products. Labels show the item name above a Code 128 barcode, the code and optionally the price; download as SVG or 300 dpi PNG, or print on a 50×30 mm roll or an A4 sheet of 24, singly or in bulk.
- **Stock** (`/app/stock`): levels with low/out filters, adjustments (damage, theft, count corrections…), opening stock, movement history, and the **re-order** dialog: products at or below reorder level, grouped into one draft or approved order per supplier.
- **Purchasing** (`/app/purchasing`): orders with approval, receiving (partial deliveries, batch/expiry for batch-tracked items), supplier invoices with price variance, close short, cancel, printable order.
- **Accounting** (`/app/accounting`): profit and loss, balance sheet, trial balance (printable), chart of accounts with ledgers, journals with manual entries and reversal, expenses, bank and cash accounts. Ledger and statements need the ACCOUNTING plan feature.
- **Alerts and notifications**:
  - The bell polls every 25 s; new items also appear as toasts. "Needs attention" lists live conditions: out of stock, low stock, batches expiring within 30 days, overdue customer invoices, supplier bills due within 7 days, orders awaiting approval, late deliveries, subscription problems.
  - Events notify people with the matching permission (not the person who did it): low/out of stock after a sale or adjustment, stock adjustments, sales, cancelled sales, credit invoices, customer near credit limit, customer payments, purchase orders awaiting approval, goods received, supplier invoices, expenses, manual journals.
  - A background job (`ScheduledJobs.alerts`, hourly, first run 3 minutes after start) sends daily digests and reminders, each once (deduplicated by key).
  - Each person chooses in app, ring (alarm on devices) and email per alert type on Notifications → Alarms and preferences.
- **Alarms (Web Push)**: migration V11, `notification/PushService`, `WebPushCrypto`, `PushController`; `src/sw.ts`, `src/pwa/push.ts`, `src/pwa/pushMessage.ts`, `src/lib/alarm.ts`.
  - Devices ring like phone notifications, including the installed app and when InventryPro is closed. Each device turns it on once ("Turn on alarms": a prompt on every screen until dismissed, and Notifications → Alarms and preferences). iPhone/iPad: only the installed app (Apple's rule); the app explains this.
  - Notifications are their own push outbox (`notifications.push_due_at`). A job (`ScheduledJobs.push`, every 3 s) sends what is due, encrypted (RFC 8291) and VAPID-signed (RFC 8292) with the JDK only; no new dependencies.
  - **Critical** (e.g. out of stock): `Urgency: high`, stays on screen (`requireInteraction`), long vibration, rings again every 5 minutes, 6 rings in all. **Warning** (low stock, overdue invoice, bill due, late delivery): every 15 minutes, 3 rings. Others ring once. Reminders replace the previous notification (same tag and `Topic`) and ring again.
  - Tapping the notification or its **Acknowledge** button marks it read through a signed token (`POST /api/public/push/ack`), which stops the reminders on every device. Marking read in the app does the same.
  - While the app is open, it sounds its own alarm (Web Audio, no files): a siren every 10 s for critical, a double beep every 30 s for warnings, a chime for the rest, with a red banner across every screen until acknowledged ("Silence 5 min" pauses the sound only). Unacknowledged alarms from the last 24 hours ring again when the app opens. The tab title flashes when hidden; the installed app's icon shows the unread count. Sound, repeat, level and volume are per device.
  - Signing out removes the device, so a shared till does not ring for the previous person; signing in on a device that already allows notifications adds it for the new person.
  - The VAPID key pair is created on first use and stored sealed with `APP_ENCRYPTION_KEY` (`web_push_keys`). Only HTTPS endpoints at the browsers' push services are accepted (`app.push.allowed-hosts`), so a subscription cannot make the server call another address. Dead subscriptions (404/410, or 20 failures in a row) are removed.
  - Settings: `PUSH_ENABLED`, `PUSH_CONTACT` (see `.env.example`).

### Staff, roles, branches, activity log and reports

Migration V12 adds the Store Manager and Inventory Manager roles to every business, `till_sessions`, and indexes for the activity log and reports.

- **Team and branches** (`/app/team`, needs `users.manage` or `branches.manage`):
  - Staff: add a person with one or more roles, limited to chosen branches or all of them. Give them a sign-in by email invitation, or by a temporary password shown once, which they must change at first sign-in. Edit, deactivate, resend an invitation, or set a new temporary password (this also unlocks a locked account and signs them out everywhere). The list shows roles, branches, last sign-in and last activity.
  - Branches and stores: add and edit branches (active, reserved, inactive) and their stores. Each card links to that branch's report and activity.
  - Roles: Owner, Store Manager, Cashier, Inventory Manager, Accountant and the other built-in roles, each with what it can do. Custom roles need the Advanced controls plan feature.
  - Built-in roles: a **Cashier** sells at the till, sees only their own sales and cannot cut prices, give large discounts or cancel sales. A **Store Manager** runs a branch: sales, cancellations, discounts, stock counts and transfers, receiving, expenses, and that branch's reports and activity. An **Inventory Manager** runs products, stock and purchasing, without sales or money. Role changes apply on the person's next request.
  - Branch limits are enforced by the API, not only the menu: a person limited to one branch cannot read or sell another branch's stock, and their reports, activity, dashboard figures, stock movements and branch list cover only their branches.
  - A screen typed into the address bar without the permission for it shows "No access" (its menu item is hidden too).
  - Stock alarms follow branches. With several branches, the hourly scan sends one out-of-stock and one low-stock alert per branch, to that branch's people and to those who see every branch; "Needs attention" shows a branch-limited person only their branches' stock.
- **Activity log** (`/app/activity`, needs `audit.view`): every recorded action, with person, branch, area (sales, stock, purchasing, money, team, settings), period and sign-ins filters; details of each entry with before/after values where kept; CSV export. Entries cannot be edited or deleted (database triggers since V7). Sales are never deleted, only cancelled, and a cancellation is logged and alerts managers.
- **Reports** (`/app/reports`, any `reports.*` permission): for a period and one or all branches:
  - headline figures and a table per branch: sales, net sales, VAT, discounts, gross profit (with cost permission), credit sales, returns, cancellations, money in, stock value, low and out of stock, purchases received, expenses, activity;
  - sales by day/week/month per branch (chart with a table view);
  - per person: sales, discounts, cancellations, money received, till differences, items removed before payment, reprints, red flags, sign-ins and last activity;
  - best sellers, payments by method, stock movements, **Loss prevention** and **Tills and cash-ups** (below);
  - CSV export of each table.
- **Tills and cash-ups** (`sales/TillService`): the POS shows a till bar. The cashier opens a till by counting the float and closes it with a **blind count**: they enter the cash in the drawer without being shown what the system expects. Expected cash = float + cash sales + cash customer payments − cash paid out (supplier payments and expenses from a cash account) by that person in that branch while the till was open. Taking cash with no till open opens one automatically, so no cash goes uncounted. Managers see expected cash live and can close anyone's till from Reports. The dashboard warns about tills left open from an earlier day.
- **Theft and cash alerts** (`audit/LossPrevention`, notification type "Possible theft or cash problems", ringing as an alarm). Each is logged as `FLAG_…` and alerts the owner and anyone with `audit.view` for that branch, except the person who did it:
  - a till closed short (critical from ₦5,000 or 2% of the expected cash) or over;
  - a sale below cost (critical), a price cut at the till, a discount over the limit, or a sale dated in the past;
  - items removed from a cart, or a cart cleared, before payment: every removal is logged; ₦20,000 or more at once, or a fifth removal by one person in a day, alerts;
  - a receipt or invoice printed again more than once, or for a cancelled sale;
  - stock written off as theft or loss, or ₦50,000 or more (critical from ₦100,000);
  - a product's selling or wholesale price lowered (old and new prices are kept for all price changes);
  - a customer's credit limit raised (old and new limits are kept);
  - an account locked after repeated wrong passwords (critical).
  Cancelled sales already notified managers, and stock adjustments already notified stock managers.
- **Lifetime businesses** do not see Subscription anywhere: not in the menu, the dashboard plan card, upgrade notices or notification preferences, and `/app/billing` sends them to the dashboard.

### Separation between businesses

- Every server query is tied to the signed-in business (`TenantDb` refuses SQL without `:tenantId`); scheduled jobs switch business with `TenantContext.runAs`; push messages are matched by business and person.
- The web app throws away everything it holds (cached lists, notifications, screen state) whenever the signed-in person changes (`AccountScope` in `App.tsx`). Before this, signing out and into another business in the same window could briefly show the previous business's notifications and lists.
- The till cart and the chosen store are remembered per person on the device. Signing in as someone else on a device closes the previous person's notifications still on its screen and clears the app icon count.
- `BusinessIsolationTest` registers two businesses, gives A a product, a sale and stock alerts, and checks that B sees none of it in any list, alert, notification, report or activity log, and cannot reach A's records or stores by id.

### Bargaining and split payments (migration V13)

- **Bargaining.** A new permission, `sales.negotiate`, lets staff type the price agreed with the customer. It is given to Cashier, Store Manager, Sales Representative and Business Administrator.
  - Each product can have a **lowest price**. Below it the sale is refused ("A manager must approve a lower price"); people with `sales.price_override` can go lower, and that alerts the owner.
  - The list price is kept on every sale line (`sale_lines.list_price`). Bargaining within the range does not alert anyone; selling below cost still raises a critical alert.
  - Reports show what was given away in bargaining per branch and per person, and as a headline figure.
  - The till shows the list price struck through and the lowest price under the price box.
- **Split payments.** The till takes one payment method, or a split: cash, transfer and card amounts, a "Rest" button that puts what is left on a method, references for transfer and card, cash given, and change. Receipts list each payment.

### The owner's warehouse and transfers to shops (migration V13)

- **Stores are shops or warehouses.** A warehouse holds stock for the shops and cannot sell. Only the business owner sees it, through the owner-only `warehouse.manage` permission, which can't be given to any role.
  - Staff don't see its stock anywhere: lists, product on-hand figures, reports, the dashboard, purchase orders and stock movements. Opening its stock directly gives "not permitted".
  - Staff only know that a warehouse exists, so they can ask it for stock.
- **Warehouse** (`/app/warehouse`, owner only):
  - **Stock in the warehouse.** Each product with its own warehouse re-order level and quantity, what the shops hold, what is on the way, what is on order, value and status. Opening stock, adjustments and orders from suppliers work here too.
  - **Send to shops.** One row per product and one column per shop. Shops at or below their re-order level are pre-filled, up to what the warehouse holds. The owner picks any number of shops and quantities, and one transfer is created per shop.
  - **Transfers.** Requests from shops, goods on the way and what each shop confirmed. A request can be sent with changed quantities or withdrawn; goods in transit can be called back to the warehouse.
- **Shops confirm receipt.** On Stock → "From the warehouse", staff with `inventory.transfer` count what arrived.
  - The goods enter the shop's stock at the cost they left the warehouse.
  - For anything missing, the screen asks for a reason. It is written off as stock loss and alerts the owner: "goods missing on arrival", critical from ₦20,000.
  - In the books, goods in transit sit in "Inventory in transit" until received.
- **Alerts.**
  - The warehouse has its own low and finished alerts, for the owner only.
  - Shop low and out-of-stock alerts count shop stock only, since stock in the warehouse can't be sold yet.
  - The owner is told when a shop asks for stock. The shop is told when goods are on the way, and "Needs attention" shows deliveries waiting to be confirmed.
- **Re-order three ways** (Stock → Re-order):
  1. **Refill from the warehouse.** Shop managers ask the owner, without seeing the warehouse's stock. The owner sends directly and sees what the warehouse holds.
  2. **Order from a supplier for this shop.** Purchase orders delivered to the shop.
  3. **Order from a supplier for the warehouse.** Based on the warehouse re-order levels; owner only.
  Suggestions subtract goods already requested or on their way.

### Customers and best sellers in reports

- **Customers who bought the most.** The top 20 named customers by spend, with visits, share, amount on credit, last visit, and what each bought most (expand a row for their top 5 items). Walk-in sales are shown as a total. CSV export.
- **Most sold items** by quantity, next to the biggest earners by value. The headline shows the most sold item and the best customer.

### PWA

- Manifest and icons.
- Service worker: precaches static build files only; never caches API responses or pages.
- Offline page and an offline banner.
- **Install the App Here** button in the landing header, hero, app header and mobile menu. It shows an iOS "Add to Home Screen" guide, and a note on browsers without install support. It is hidden once the app is installed.
- Update prompt, held back while a payment is in progress.

### Packaging and configuration

- Docker: `deploy/docker/api.Dockerfile` and `web.Dockerfile`, both multi-stage, the API running as a non-root user. nginx (`deploy/nginx/`) serves the app and forwards `/api`, with security headers and correct caching.
- `.env.example` and `.env.development`; `application-{dev,test,staging,prod}.yml`.

### Tests (all passing)

- **Backend:** 19 integration tests against a real MySQL 8.4 (Testcontainers) and a fake Paystack server: `PaystackSettingsTest` (10), `LifetimePlanTest` (7), `PlatformAdminScreensTest` (2). Run with `mvn test` in `apps/api` (needs Docker).
- **Frontend:** 24 tests (Vitest): install button, update prompt, API client, Paystack panel, the Code 128 barcode encoder, the push notification builder and the alarm logic. Run with `npm test` in `apps/web`. `npm run lint`, `npm run typecheck` and `npm run build` are clean.
- **Web Push crypto:** `WebPushCryptoTest` (3) reproduces the RFC 8291 worked example byte for byte and verifies VAPID tokens. It needs no Docker: `mvn test -Dtest=WebPushCryptoTest`.
- **Business modules:** exercised end to end against the running stack (see below), plus:
  - `BusinessIsolationTest` (1): two businesses never see each other's data;
  - `WarehouseTransferTest` (1): warehouse hidden from a cashier, sales refused from the warehouse, 10 sent and 9 received with the shortfall written off and flagged, goods in transit cleared in the books, bargaining refused below the lowest price and accepted above it with a cash + transfer payment, and the report figures.
  With the earlier tests: 24 backend tests, all passing.
- **Staff, branches and theft alerts:** a script run against the stack as the QA business's owner, a Lekki cashier and a Lekki store manager (26 checks, all passing; see below).

### Checked by hand in a browser (Compose stack and dev server)

1. Admin first sign-in and forced password change.
2. Paystack panel:
   - switching on with no key is refused;
   - a key with the wrong prefix shows an error under the right field;
   - a made-up key is rejected by Paystack's real API and nothing is stored.
3. Sign-up of a test business.
4. Sandbox checkout. The subscription stayed in trial until the payment was approved, then became active.
5. Admin granted Lifetime; the business's Subscription page shows nothing to pay.

### Business modules, checked in the browser and against the API (QA business)

- POS: scanning a barcode adds the item; scanning again adds one; a scanner burst works with focus anywhere on the page. Editing quantity and price updates the total (VAT included). Checkout with cash tendered shows the receipt with change; Print sends the 80 mm receipt to the print dialog.
- Labels: the label shows the item name, bars, code and price. Rendered and downloaded PNG labels (591×354 px, 300 dpi) decode with a real barcode reader to the product's code, numeric and alphanumeric.
- Re-order: a product under its level appears with supplier, suggested quantity and last price; raising creates an approved order. Receiving, supplier invoice, and the order closing all work from the order screen.
- Credit invoice: customer terms and credit position are applied; totals include VAT.
- Accounting: profit and loss ties to the sales; the balance sheet balances; trial balance debits equal credits.
- Alarms, through Mozilla's real push service with a stand-in device that registers like Firefox and decrypts each message: the test alarm arrived; an out-of-stock alarm arrived about a second after the sale that caused it, rang again as reminder 2 of 6, stopped after the token acknowledgement, and nothing further was sent. The alarm banner, Acknowledge all, sound samples and the device card work in the browser.

### Staff, branches and theft alerts, checked against the API (QA business)

The owner created a Lekki branch and added a cashier and a store manager limited to it, each with a temporary password that they replaced at first sign-in. Then:

- The cashier sees only Lekki and its store. They get "not permitted" for the staff list, reports, the activity log, head-office stock and selling from the head-office store, and for cutting a price at the till.
- A cash sale by the cashier opened a till automatically; the cashier was not shown the expected cash, but the store manager was (₦118,250).
- The store manager's reports and activity log cover only Lekki; they cannot open the staff list.
- The owner received, in order: "Tunde Bello has removed items from carts 5 times today", "cleared a cart worth ₦110,000 before payment", "Ngozi Eze reprinted the receipt for INV-000007 2 times", "changed prices or dates on INV-000008" (discount over the limit), "Tunde Bello's till is short by ₦6,000" (critical) and "account was locked after repeated wrong passwords" (critical).
- The owner's temporary password unlocked the cashier, who then chose a new one.
- The owner's report showed both branches' sales and per-person voids, reprints, red flags and the ₦6,000 till shortage.

In the browser, as the owner:

- Team listed the owner, the store manager and the cashier with their roles, branches, last sign-in and last activity.
- The alarm banner was ringing for the cashier's lock-out.
- Reports showed the branches side by side, the Loss prevention counts and list, and the short till.
- On the POS, the till bar opened a till with a ₦20,000 float and closed it with a matching count, showing "Balanced" and the breakdown.
- The activity log filtered to the cashier, sign-ins included.

In the browser, as the Lekki cashier:

- The menu shows only Dashboard, Point of sale, Sales, Customers, Inventory, Stock and Notifications.
- Typing `/app/reports` or `/app/team` shows "No access".
- The dashboard shows only their own sales.
- The till bar offers Open till.

### Warehouse, transfers and bargaining, checked against the API and in the browser (QA business)

- **Through the API** (a script, all passing):
  - The owner added "Central Warehouse"; a store manager couldn't.
  - Staff got "not permitted" for warehouse stock. Their store list and product on-hand exclude it (17 for staff, 57 for the owner).
  - The Lekki manager asked for 6 panels and 2 batteries; the owner sent 5 panels and 2 batteries. The owner also sent to Main Store and Lekki in one go, creating two transfers.
  - The manager saw only Lekki's transfers and confirmed one with a panel missing (critical alert to the owner; 4 panels entered stock), and the other in full. They couldn't confirm Ikeja's.
  - A cashier sold at a bargained price paid by cash, transfer and card. Below the lowest price was refused.
  - Reports showed bargaining by branch and person, top customers with what they bought most, most sold by quantity, and the warehouse figure (owner only).
- **In the browser, as the owner:**
  - Warehouse → Send to shops pre-filled Main Store's battery need. I added Lekki, set 6 and 2, and sent: TRF-000004 and TRF-000005 were created and the warehouse fell from 38 to 30 units.
  - Stock → "From the warehouse" → Confirm receipt with 5 of 6 required a reason, then showed "Goods missing: ₦150,000".
  - At the till, a ₦104,000 agreed price (list ₦110,000 struck through) was paid ₦50,000 cash and ₦61,800 transfer, with ₦60,000 cash given and ₦10,000 change. The sale stored both payments and the list price.
  - Reports showed the best customer, the most sold item, ₦11,000 given away in bargaining and the warehouse figure.

## Bugs found and fixed in this round

- Data from one signed-in account could show briefly after signing in to another account or business in the same window, because the web app's cache was never cleared. Fixed, as described under "Separation between businesses".
- The shop re-order list failed with an SQL error (a text block glued "NULL" to "AS"). Fixed before release.

- The activity log's person filter was always empty. Its query failed because a Java text block lost the space before `GROUP BY`.
- Loss prevention counted an alert on top of the event it was about (6 removals showed as 9). The "5 removals today" alert was logged again on every later removal. A lock-out alert was logged without the person, so it did not appear in their activity.
- A balanced till showed "Cash paid out −₦0.00".
- The hourly stock scan sent whole-business stock alarms to everyone, so a Lekki cashier was rung about Ikeja's stock. It now sends per branch. Typing the address of a screen without permission showed it stuck on "Loading…", with every branch in its picker. It now shows "No access", and the branch list holds only the person's branches.

- Pressing Escape in the product or customer search used to close the whole dialog (losing a draft invoice). Fixed: Escape now only closes the suggestions.
- Admin business and payment lists failed with an SQL error. A Java text block lost the space before `FROM`.
- A Paystack key that Paystack rejected was still saved as enabled. Keys are now validated before anything is written.
- A payment completed after an administrator voided its invoice (plan change, or Lifetime grant) would have overwritten the new plan. It is now recorded without changing the plan and flagged as `PAYMENT_NEEDS_REFUND`.

## Not verified

- **The store manager's and inventory manager's screens in a browser.** The store manager's access was checked through the API; the cashier's and owner's screens were checked in the browser.
- **Hiding Subscription for Lifetime businesses in a browser.** The QA business is not on Lifetime, and the two Lifetime/real businesses on this machine were left alone.

- **A real Paystack test payment.** Your test keys are needed. Webhook delivery from Paystack also needs a public URL; locally, payments are confirmed when the customer returns.
- **Service worker registration in a real browser.** The embedded browser used for checking never requests the worker script. The built worker and its precache list were inspected instead.
- **Building the Docker images on a machine with no caches.** They were built on this machine.
- **Alarms on real phones and desktop browsers.** The embedded browser used for checking blocks notifications and service workers, so the service worker's push and tap handling ran only as unit-tested code and in the built file, not on a device. Delivery through Mozilla's push service was verified end to end; Google's (Chrome/Android) and Apple's (iPhone) were not. Apple also needs `PUSH_CONTACT` set to a real address. Try it: Notifications → Alarms and preferences → Turn on alarms → Send a test alarm.
- **Sound in a closed or backgrounded app.** When the app is closed, the sound is the phone's or computer's notification sound (the system decides volume and do-not-disturb); the in-app siren plays only while InventryPro is open, and browsers require one tap on the page before any sound.

## Known gaps in what exists

- Transfers move stock from a warehouse to shops only. There are no shop-to-shop transfers, and serial or batch-tracked products can't be transferred yet.
- A warehouse belongs to a branch, for the books. Its stock is kept out of that branch's shop figures, and the owner sees it separately.

- Till cash-up counts one total. It has no count by note and coin, and no cash drops or transfers between tills during the day. Cash refunds are not tracked because sales returns are not built.
- The theft and cash alert limits (₦5,000/2% till shortage, ₦20,000 removal, 5 removals a day, ₦50,000/₦100,000 write-off) are fixed in code. They are not yet business settings.
- A removed cart line is reported by the browser after the fact. Someone who edits the page or blocks the request can avoid the log. The till count still catches the cash.

- Signing up does not record a "last sign-in" time, so the admin business page shows "—" until the owner next signs in.
- Support access to a business's data, support requests, announcements management and the system-health screen are not in the admin portal yet. The API has `/api/platform/health`; the other features are not built.
- Refunds are not automated: `PAYMENT_NEEDS_REFUND` and `DUPLICATE_PAYMENT` entries in the audit log must be refunded from the Paystack dashboard.

## Not started

- Quotations, sales returns/credit notes, shop-to-shop transfers, stocktakes, opening-stock import from Excel.
- POS sale of serial- or batch-tracked products (the API refuses them with `TRACKED_PRODUCT`; receive them through purchasing).
- A business settings screen (name, address, VAT, receipt footer). The API exists from the first round but has no frontend.
- Bank reconciliation, year-end close, tax returns, Excel/PDF export.
- File storage (local/S3) implementation.
- Backup/restore scripts (`scripts/db-*.sh`), the `deploy/` scripts and documentation folders, the remaining docs listed in the brief, end-to-end tests, and the backup/restore simulation.

## Design decisions to keep

- **Data access.** Master data uses JPA with Hibernate `@TenantId`. Ledgers and documents use SQL through `TenantDb`, which rejects statements without `:tenantId`. Platform-level code uses `NamedParameterJdbcTemplate` directly.
- **Single writers.** All journals go through `PostingService`; all stock changes through `StockLedger`; receivables and payables through `OpenItems`.
- **Posting.** Posting endpoints run inside `Idempotency.run(...)`. Lock stock rows first (`StockLedger.lock`), then take document numbers.
- **Costing.** Weighted average cost is per product per warehouse. Movement values are rounded to 2 dp and posted to the ledger unchanged.
- **Access annotations.** Every controller method needs `@Can`, `@TenantUser`, `@PlatformRole` or `@PublicEndpoint`, or the application refuses to start.
- **Payments.**
  - Gateways are picked by `PaymentGateways`: Paystack when it is switched on with a key; otherwise the sandbox (dev/test profiles only); otherwise "payments not configured" (503).
  - Each payment stores its provider and test/live mode, and is verified with the same ones.
- **Lifetime plan.** The database enforces lifetime plans (`billing_type = 'LIFETIME'`: zero price, no trial, never public) and lifetime subscriptions (`billing_cycle = 'LIFETIME'`: ACTIVE, no period end).
- **Java text blocks** strip trailing spaces. End a text block on its own line before concatenating more SQL.
- **MySQL** needs `log_bin_trust_function_creators=1` for the V7 triggers. `lines` is a reserved word: do not use it as an alias.
- **Branch scope.** Lists and reports filter by the user's branches through `BranchScope`; owners and all-branch users see everything.
- **Sale amounts** are computed on the server (line, discount, VAT per line, half-up to 2 dp). `apps/web/src/lib/pricing.ts` mirrors it for display only. A payment may not exceed the total; extra cash is `amountTendered`, and the receipt shows the change.
