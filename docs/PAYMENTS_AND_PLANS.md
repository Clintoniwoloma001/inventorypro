# Paystack payments and the Lifetime plan

## Turning on Paystack

Paystack keys are entered in the platform admin portal. They are stored in the database, so no restart or redeploy is needed.

1. Sign in at `/admin/login` (locally: http://localhost:5173/admin/login) as a **super administrator**. Billing and support staff cannot see or change keys.
2. Open **Settings → Paystack**.
3. From the Paystack dashboard (**Settings → API Keys & Webhooks**), paste:
   - the **test** public key (`pk_test_…`) and secret key (`sk_test_…`), and/or
   - the **live** public key (`pk_live_…`) and secret key (`sk_live_…`).
4. Choose the mode (**Test** or **Live**), switch on **Take subscription payments with Paystack**, and press **Save payment settings**.

When you save with Paystack switched on, InventryPro first asks Paystack whether the secret key for the chosen mode is valid:

| Paystack's answer | What happens |
|---|---|
| Key accepted | Settings saved; checkout uses Paystack from the next payment. |
| Key rejected | **Nothing is saved**, and Paystack is not switched on. |
| Paystack unreachable (network) | Settings are saved and the failed check is shown; use **Test connection** later. |

Other behaviour:

- **Secret keys are write-only.** They are encrypted (AES-256-GCM, key from `APP_ENCRYPTION_KEY`) before storage. The panel only shows their first and last characters. Leave a secret field empty to keep the saved key; use **Remove test/live keys** to delete them.
- **Switching mode is safe for payments in progress.** Every payment remembers whether it was made in test or live mode, and it is always verified with the key of that mode.
- **Turning Paystack off** stops new online payments. Locally (dev profile only), checkout then falls back to a built-in test page at `/sandbox-checkout`. That page and its API do not exist in the staging or production profiles.
- `PAYSTACK_SECRET_KEY` in the environment is only a fallback, used while no key has been saved in the panel.
- Every change is written to the platform audit log.

### Webhook URL

The panel shows the webhook URL, `APP_API_URL/api/webhooks/payments/paystack`. Paste it into Paystack for each mode you use.

- Paystack must be able to reach this URL from the internet, so on a local machine (`localhost`) webhooks do not arrive.
- Payments still complete locally: when the customer returns from Paystack, InventryPro asks Paystack directly whether the payment succeeded.
- A background job also re-checks unfinished payments every 30 minutes.
- In production, set `APP_API_URL` to the public HTTPS address of the API.

### What is trusted

- A subscription is activated only after InventryPro verifies the payment with Paystack, server to server, and the amount and currency match the invoice.
  - Arriving on the return page proves nothing by itself.
  - A webhook with a bad signature is rejected.
  - Replayed webhooks are ignored.
- A payment that completes after its invoice was voided is recorded but changes nothing. This happens when an administrator changes the plan or grants Lifetime while the customer is on the payment page. It is logged as `PAYMENT_NEEDS_REFUND` in the platform audit log so that staff can refund it.

### Testing with Paystack test keys

With test keys in **Test** mode, pay using Paystack's test cards (see Paystack's documentation, "Test Payments"). No real money moves. The admin dashboard counts test-mode revenue separately from live revenue.

## The Lifetime plan

A business on **Lifetime**:

- is never invoiced or charged, and its plan never expires;
- cannot check out, renew, downgrade or cancel. The API refuses with `LIFETIME_PLAN`, and its Subscription page simply says there is nothing to pay;
- is skipped by the renewal job;
- is not counted in MRR or ARR.

Lifetime is **never sold online**: the home page shows it as "Price is based on discussion" with the support email (Settings), and it does not appear on the sign-up form or the checkout. Only platform administrators (super admin or billing) can give it:

- **Existing business:** Platform admin → **Businesses** → open the business → **Change plan** → *Lifetime* → enter a reason → **Apply**. Any open invoice is voided and auto-renew is switched off.
- **New business:** Platform admin → **Businesses** → **New business**, choose *Lifetime*. The owner receives an email invitation to choose a password.

What Lifetime allows is set under **Plans → Lifetime → Edit**. By default it has the Business plan's limits (10 branches, 15 users, all features).

- Its price and trial are always zero, and it can never be made public; the database enforces both.
- A plan cannot switch between recurring and lifetime while businesses are on it.

**Moving a business off Lifetime:** use **Change plan** and pick a recurring plan and cycle. The business stays active and gets the configured grace days (`billing.grace_days` in Settings, default 7) before its first payment is due.

Every grant or change is recorded in the platform audit log with the reason, and in the business's own audit trail.
