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
| Front desk, visits, charts, wards, medicines, theatre, services | `hospital/clinical/` | `/hospital/front-desk`, `/clinical/...`, `/pharmacy` |
| Laboratory | `hospital/clinical/LabService` | `/hospital/lab`, `/laboratory` |
| Appointments and public booking links | `hospital/booking/` | `/hospital/appointments`, public booking pages |
| End-of-day stock accountability | `hospital/clinical/` | `/hospital/accountability` |
| Patient bills, receipts, service prices, scan and charge | `hospital/money/` | `/hospital/bills`, `/dispensing/new` |
| Payroll, loans, assets, documents, tasks, owner dashboard | `hospital/management/` | `/hospital/payroll`, `/assets`, `/library`, `/tasks`, `/dashboard` |
| Blood bank, immunisation, kitchen, HMO prices and claims | `hospital/care/` | `/hospital/blood`, `/immunisation`, `/kitchen`, `/hmo` |
| Lateness penalties (pay or leave) | `hospital/LatenessService` | `/hospital/attendance?tab=lateness` |
| Maternity, gynaecology, fertility and IVF | `hospital/specialty/` | `/hospital/maternity`, `/fertility`, "Maternity and fertility" on a chart |
| Results and receipts sent to patients | `hospital/messages/` | `/hospital/send`, public `/document/...` |
| Patients and history from another system | `hospital/transfer/` | `/hospital/patients/import`, "Before" on a chart |
| Old bills into the accounts, files onto charts, stock lists | `hospital/transfer/OldSystemService` | `/hospital/patients/import`, `/hospital/inventory/import` |
| Barcode labels for stores and departments | `documents`, `pages/hospital/Labels.tsx` | `/hospital/inventory` |
| Accounting (the Business OS pages) | `accounting/` | `/hospital/accounting` |
| Daily report | `daily/` | `/hospital/daily-report`, `/app/daily-report` |
| Audit alerts | `audit/AuditAlerts` | notifications |
| Branding | `branding/` | `/hospital/settings`, `/admin/branding` |
| Super Admin | `platform/HospitalAdmin*`, `platform/DemoHospital` | `/admin/hospitals`, `/admin/hospitals/new`, `/admin/hospitals/areas`, `/admin/hospitals/demo` |
| Tables | `database/migrations/V19__hospital_os.sql`, `V20__clinical_records.sql`, `V22__patient_billing_and_records_import.sql`, `V23__hospital_management.sql`, `V24__lateness_penalties_and_maternity_fertility.sql` | |

## Rules worth knowing

- **Attendance** is decided by the server from the position sent: inside an active area, accurate enough, not already clocked in. It needs a connection; nothing is recorded offline. A phone can be made to report a false position, so unusual entries should still be looked at.
- **Attendance areas** are set by typing, tapping the map or "Use my current location", which then asks for the radius (10 to 5,000 m). The walk test shows live where the area starts and stops and records no attendance.
- **Dispensing** is tied to a patient (number and name). The same drug before its refill date needs a reason and its own permission, and the owner is alerted. Records can't be edited or deleted, by the application or by SQL (database triggers); a mistake is corrected by a return, which is a new record.
- **Receipts:** goods from a supplier or a store are confirmed by somebody on the receiving side. A shortage raises an alert. Unconfirmed receipts are reminded once.
- **Approval workflows** are versioned. Requests under way keep the version they started with. Nobody approves their own request.
- **Lateness penalties** are set and waived only by the owner or somebody with the administrator role; it is not a permission that can be given away. A person's own rule is used instead of the one for everybody. Penalties are worked out again from attendance whenever it changes, so a corrected record corrects the penalty. Cash comes off the next payroll, as far as the pay allows, and a waived penalty already taken is given back on the next one. Whether a fine may be taken from wages is a legal question for the hospital.
- **Maternity and fertility forms** are defined once, in `RecordForms`; the server checks entries against them and the screens draw from them. Limits only catch typing slips and are not reference ranges. Entries are never edited: a wrong one is crossed out with a reason. Egg, sperm and embryo steps need signed consent and a second person as witness. The laboratory opens the fertility file but not the medical chart, and that is logged.
- **Email** never names patients or drugs given to them. Demo hospitals send no email.
- **Stock leaves once.** Dispensing or recorded use moves stock; prescribing, ordering a test and giving a dose never do. `ClinicalTest` and `AcceptanceScenariosTest` prove it; keep them passing.
- **Patient bills:** an item is charged only as part of handing it over, so stock and money agree. What was done and not billed is listed under Patient bills. An item without a price cannot be charged until somebody enters one.
- **Stays, consultations and blood** are put forward for billing once the hospital has a price for them: bed days (price named after the ward, or the only bed price), a consultation the doctor started, and "Blood transfusion". Days already billed are left out, so a long stay can be billed in parts.
- **Records from another system** are kept as they were, never edited, and shown apart from records made here. A file can be sent again: nobody is added twice, and an entry that changed there is kept as another version. Two people with the same number but another name or birthday stay two people. The transfer file is JSON, `{"format":"hospital-os-transfer","version":1,"source","patients","records"}`; fields are in `PatientImportService.Person` and `Entry`. CSV and Excel work too, with the columns confirmed on screen.
- **Old bills** stay history until somebody with the right to adjust bills puts them in the accounts. Each keeps its number and day, carries `imported_from` and `imported_ref`, and goes in once. What was owed there is owed here; what was paid there goes against opening equity, never into cash. Estimates and cancelled bills stay history. Reports name them "Imported from …", and they never appear in the bulk list of reminders.
- **Old stock** never changes an item already here by name. Quantities are opening stock; an expired batch comes in as expired and cannot be given out; an item without a price says so. Nothing missing is filled in.
- **Old files** go on the chart of the patient named at the start of the file name, once. A zip of them can be sent as it is. It needs the right to open that chart.
- **Restocking** (`RestockService`, Inventory → To restock). Everybody buys through a requisition and receives on its order. Somebody with `purchases.approve` or `org.manage` may also record goods already bought: it makes an approved order, its receipt and, with an invoice number, the supplier's bill, and the audit trail says there was no requisition. New stock is always a new batch; an expired or undated pack is refused, and so is a known batch number with another expiry date. Expired packs are written off, never topped up.
- **Request limits** are counted per signed-in person, with a ceiling per internet address, because a hospital's staff share one connection. Sign-in stays limited per address.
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

## Who sees which patient

- The owner, administrators, the front desk and the HMO officer see every patient's registration. Doctors and nurses see the patients assigned to them, booked with them, seen by them or on their ward (`CareTeamService`). The front desk, an administrator or the owner can assign or hand over a patient; the chart then opens with its whole history.
- Nobody changes an entry somebody else wrote. Corrections are added beside the first version. Opening a chart is recorded, and the audit log cannot be edited.
- An owner who is also a doctor has "The hospital" and "My day" on the dashboard, and "Mine" and "Everybody's" on patients, the queue and appointments.

## Staff accounts

**Branches, wards and beds** are set under **Settings**. A branch has its own stores, cash account and staff; the plan limits how many there may be. A ward takes a number of beds (named Bed 1, Bed 2 and so on) or names of your own, and belongs to the branch of its store. **Branding** holds the browser icon; InventryPro's shows only while none is set.

**Can we trust the figures?** (Hospital figures) lists what is missing from the records right now, whatever dates are chosen, with every record behind each number and who should close it. A missing cost or expiry date is entered there. Checks with nothing recorded yet are shown apart from those that found nothing wrong.

**Dashboard figures** count what an old system held on the days it happened, and say so on the card. Income and surplus follow the accounts: a bill counts on the day it is made, paid or not, and costs count only once entered.

The owner and administrators add staff with a sign-in email and a password they choose, or an emailed link with which the person sets their own, and can reset either later for any branch (**Team and branches**). The Super Admin can do the same from the hospital's page. A password given by somebody else must be changed at the first sign-in. An administrator cannot change the owner's.

Staff can be brought in from CSV, Excel or Word (**Staff, Import**); each row is checked first, and nobody is added twice. **Staff, Accounts** then gives sign-ins to everybody who has none.

## Recruitment

The owner, administrators and HR officers (`recruitment.manage`) write a job with its needs, post it, and share `/jobs/{slug}` or the hospital's `/careers/{slug}`. Applicants send a PDF or Word CV with their consent; staff can also add CVs in bulk.

`JobMatch` gives each CV a percentage: a must-have counts 3, a helpful need 1, and years of experience 3 (in part when short). Every point shows the words it was found in. Nothing about age, sex, religion or marital status is read or scored, and nobody is rejected automatically. A CV that is a picture gets no percentage and is marked to be read by a person. Hiring puts the person on the staff register. Details can be removed for good once an application is decided.

## Booking link

**Appointments, Share booking link** (owner and administrators, `appointments.settings`) makes links for every doctor, a specialty or one doctor, with code for a website, words for social media and a QR code. Only `/book/*` may be shown inside another website. The form asks for free times again every 15 seconds; when a day is full it offers the doctor's next open days and other doctors free that day, and the server checks the limit again when the booking is sent.

## Each hospital's data is its own

Every query carries the signed-in person's own hospital, and foreign keys join on the hospital as well as the record, so one hospital's record cannot point to another's. `TenantSeparationTest` signs in to one hospital and tries every address of the API with another hospital's record numbers; a new endpoint is covered as soon as it exists.

## Emails and scheduled work

Jobs run only while the API is up, and it sleeps after about 5 minutes without visitors. `vercel.json` in the repository root has four daily calls (07:02, 13:02, 18:02 and 21:02 Lagos time) that wake it; Vercel's free plan may run them up to an hour late. A report that is due is sent when the API next wakes, once per day. "Send now" works at any time.

Business OS has the daily report too, switched off until a business turns it on.

## Releasing

Do this in order; the web app needs the new API.

1. Take a database backup in Supabase.
2. From this branch: `bash deploy/scripts/vercel-api-setup.sh --deploy`. The API applies new migrations (V20, V22 and V23 for the clinical and management release) when it starts. No new environment variables are needed.
3. Check `https://inventoryproone-api.vercel.app/api/public/info` and sign in to an existing business.
4. Merge the branch into `main` and push; Vercel builds the web app.
5. Check `/`, `/app`, `/hospital`, `/hospital/login` and `/admin`, then create the demo hospital.

**Going back:** redeploy the previous API and web versions in Vercel. the migrations only add. Leave them in place.

**Do not deploy an API preview** with the production settings: it would connect to the live database and run the new migrations on it.

## Known limits

- A CV that is a scan or photo cannot be read automatically. HMO claims are sent as a printed list or file: no HMO is connected directly.
- Payroll tax bands and pension rates must be checked with the hospital's accountant and confirmed before the first payroll can be approved. Vaccine schedules are entered by the hospital; none is built in.
- Files attached to records in an older system are listed by name, not copied.
- The currency is naira.
- An email address belongs to one organisation, so an owner of two hospitals needs two addresses.
- Not tried on real devices: GPS on a phone, installing the app, push notifications.
- Not checked against live services: Brevo delivery of the new emails, and Paystack for hospital plans.
