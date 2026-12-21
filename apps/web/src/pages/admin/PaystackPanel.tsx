import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Copy, KeyRound, PlugZap, ShieldCheck, XCircle } from "lucide-react";
import { useEffect, useState } from "react";
import { ApiError, api, get } from "../../lib/api";
import { dateTime } from "../../lib/format";
import { Alert, Badge, Button, Card, Input, Spinner, Toggle } from "../../components/ui";

type Mode = "TEST" | "LIVE";

export interface PaystackView {
  enabled: boolean;
  mode: Mode;
  active: boolean;
  usingEnvironmentKey: boolean;
  test: { publicKey: string; secretKeyHint: string; hasSecretKey: boolean };
  live: { publicKey: string; secretKeyHint: string; hasSecretKey: boolean };
  lastCheck: { at: string; mode: Mode; ok: boolean; message: string } | null;
  webhookUrl: string;
  callbackUrl: string;
}

interface FormState {
  enabled: boolean;
  mode: Mode;
  testPublicKey: string;
  testSecretKey: string;
  livePublicKey: string;
  liveSecretKey: string;
}

/**
 * Paystack keys for subscription payments. Secret keys are write-only: the API returns only their last four characters,
 * so the fields stay empty and a blank field keeps the saved key.
 */
export function PaystackPanel() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["admin", "paystack"], queryFn: () => get<PaystackView>("/api/platform/settings/payments/paystack", "admin") });
  const [form, setForm] = useState<FormState | null>(null);
  const [error, setError] = useState<ApiError | null>(null);
  const [saved, setSaved] = useState(false);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    if (q.data && !form) {
      setForm({ enabled: q.data.enabled, mode: q.data.mode, testPublicKey: q.data.test.publicKey, testSecretKey: "", livePublicKey: q.data.live.publicKey, liveSecretKey: "" });
    }
  }, [q.data, form]);

  const save = useMutation({
    mutationFn: (body: object) => api<PaystackView>("PUT", "/api/platform/settings/payments/paystack", { realm: "admin", body }),
    onSuccess: (v) => {
      qc.setQueryData(["admin", "paystack"], v);
      setForm({ enabled: v.enabled, mode: v.mode, testPublicKey: v.test.publicKey, testSecretKey: "", livePublicKey: v.live.publicKey, liveSecretKey: "" });
      setError(null);
      setSaved(true);
    },
    onError: (e) => {
      setSaved(false);
      setError(e as ApiError);
    },
  });

  const test = useMutation({
    mutationFn: (mode: Mode) => api<{ ok: boolean; message: string }>("POST", "/api/platform/settings/payments/paystack/test", { realm: "admin", body: { mode } }),
    onSettled: () => qc.invalidateQueries({ queryKey: ["admin", "paystack"] }),
  });

  if (q.isLoading || !form) return <Card title="Paystack">{q.isError ? <Alert tone="error">Could not load the payment settings.</Alert> : <Spinner />}</Card>;
  const v = q.data!;
  const set = (patch: Partial<FormState>) => {
    setSaved(false);
    setForm({ ...form, ...patch });
  };
  const remove = (mode: Mode) =>
    save.mutate({ ...form, enabled: form.enabled && form.mode !== mode, testSecretKey: "", liveSecretKey: "", clearTestKeys: mode === "TEST", clearLiveKeys: mode === "LIVE" });

  return (
    <Card
      title={
        <span className="flex items-center gap-2">
          Paystack
          {v.active ? <Badge tone={v.mode === "LIVE" ? "green" : "gold"}>{v.mode === "LIVE" ? "Live" : "Test mode"}</Badge> : <Badge>Off</Badge>}
        </span>
      }
      description="Businesses pay their InventryPro subscription through Paystack. Paste the keys from your Paystack dashboard under Settings → API Keys & Webhooks. Changes apply to the next payment; no restart is needed."
    >
      <form
        className="space-y-6"
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate({ ...form, clearTestKeys: false, clearLiveKeys: false });
        }}
      >
        {v.usingEnvironmentKey && (
          <Alert tone="info" title="Using the key from the server environment">
            Payments currently use PAYSTACK_SECRET_KEY from the server's configuration. Saving keys here replaces it.
          </Alert>
        )}
        {v.mode === "TEST" && v.active && (
          <Alert tone="warning" title="Test mode">
            Payments go through Paystack's test environment and no real money moves. Switch to live mode when you are ready to charge customers.
          </Alert>
        )}

        <div className="rounded-xl border border-line p-4">
          <Toggle
            label="Take subscription payments with Paystack"
            description={form.enabled ? "Checkout sends businesses to Paystack." : "Online payment is off. Businesses cannot pay or renew online."}
            checked={form.enabled}
            onChange={(enabled) => set({ enabled })}
          />
          <fieldset className="mt-4">
            <legend className="label">Mode</legend>
            <div className="grid grid-cols-2 gap-2 sm:max-w-sm">
              {(["TEST", "LIVE"] as Mode[]).map((m) => (
                <label
                  key={m}
                  className={`flex cursor-pointer items-center justify-center gap-2 rounded-xl border px-3 py-2.5 text-sm font-semibold transition ${
                    form.mode === m ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line text-slate hover:bg-cloud"
                  }`}
                >
                  <input type="radio" name="mode" value={m} checked={form.mode === m} onChange={() => set({ mode: m })} className="sr-only" />
                  {m === "TEST" ? "Test" : "Live"}
                </label>
              ))}
            </div>
          </fieldset>
        </div>

        <div className="grid gap-5 lg:grid-cols-2">
          <KeyBlock
            title="Test keys"
            mode="TEST"
            view={v.test}
            publicKey={form.testPublicKey}
            secretKey={form.testSecretKey}
            onPublic={(testPublicKey) => set({ testPublicKey })}
            onSecret={(testSecretKey) => set({ testSecretKey })}
            onTest={() => test.mutate("TEST")}
            onRemove={() => remove("TEST")}
            testing={test.isPending && test.variables === "TEST"}
            publicError={keyError(error, "test public key")}
            secretError={keyError(error, "test secret key")}
          />
          <KeyBlock
            title="Live keys"
            mode="LIVE"
            view={v.live}
            publicKey={form.livePublicKey}
            secretKey={form.liveSecretKey}
            onPublic={(livePublicKey) => set({ livePublicKey })}
            onSecret={(liveSecretKey) => set({ liveSecretKey })}
            onTest={() => test.mutate("LIVE")}
            onRemove={() => remove("LIVE")}
            testing={test.isPending && test.variables === "LIVE"}
            publicError={keyError(error, "live public key")}
            secretError={keyError(error, "live secret key")}
          />
        </div>

        {test.data && (
          <Alert tone={test.data.ok ? "success" : "error"} title={test.data.ok ? "Connection works" : "Connection failed"}>
            {test.data.message}
          </Alert>
        )}
        {test.error && <Alert tone="error">{(test.error as ApiError).message}</Alert>}
        {error && error.code !== "INVALID_KEY" && <Alert tone="error">{error.message}</Alert>}
        {saved && (
          <Alert tone="success" title="Saved">
            {v.active ? `Paystack is on in ${v.mode === "LIVE" ? "live" : "test"} mode. ` : "Paystack is off. "}
            {v.lastCheck && !v.lastCheck.ok ? v.lastCheck.message : ""}
          </Alert>
        )}

        <div className="rounded-xl bg-cloud p-4 text-sm">
          <p className="font-semibold text-navy">Webhook URL</p>
          <p className="mt-1 text-slate">
            Paste this into Paystack under Settings → API Keys & Webhooks, for each mode you use. Paystack must be able to reach it from the internet; on a
            local machine, payments still confirm when the customer returns from Paystack.
          </p>
          <div className="mt-2 flex items-center gap-2">
            <code className="min-w-0 flex-1 truncate rounded-lg border border-line bg-white px-3 py-2 text-[13px]">{v.webhookUrl}</code>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              onClick={async () => {
                await navigator.clipboard?.writeText(v.webhookUrl);
                setCopied(true);
              }}
            >
              <Copy className="size-4" aria-hidden />
              {copied ? "Copied" : "Copy"}
            </Button>
          </div>
        </div>

        {v.lastCheck && (
          <p className="flex items-center gap-1.5 text-sm text-slate">
            {v.lastCheck.ok ? <CheckCircle2 className="size-4 text-emerald" aria-hidden /> : <XCircle className="size-4 text-danger" aria-hidden />}
            Last check ({v.lastCheck.mode.toLowerCase()} key), {dateTime(v.lastCheck.at)}: {v.lastCheck.message}
          </p>
        )}

        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-line pt-5">
          <p className="flex items-center gap-1.5 text-sm text-slate">
            <ShieldCheck className="size-4 text-emerald" aria-hidden />
            Secret keys are encrypted before they are stored and are never shown again.
          </p>
          <Button type="submit" loading={save.isPending}>
            Save payment settings
          </Button>
        </div>
      </form>
    </Card>
  );
}

/** The API names the field in its message, e.g. "The live secret key should start with sk_live_". */
function keyError(e: ApiError | null, field: string) {
  return e?.code === "INVALID_KEY" && e.message.includes(field) ? e.message : undefined;
}

function KeyBlock(props: {
  title: string;
  mode: Mode;
  view: { publicKey: string; secretKeyHint: string; hasSecretKey: boolean };
  publicKey: string;
  secretKey: string;
  onPublic: (v: string) => void;
  onSecret: (v: string) => void;
  onTest: () => void;
  onRemove: () => void;
  testing: boolean;
  publicError?: string;
  secretError?: string;
}) {
  const prefix = props.mode === "TEST" ? "test" : "live";
  return (
    <div className="space-y-4 rounded-xl border border-line p-4">
      <div className="flex items-center justify-between">
        <h3 className="flex items-center gap-2 font-bold">
          <KeyRound className="size-4 text-slate" aria-hidden />
          {props.title}
        </h3>
        {props.view.hasSecretKey ? <Badge tone="green">Saved</Badge> : <Badge>Not set</Badge>}
      </div>
      <Input
        label="Public key"
        placeholder={`pk_${prefix}_…`}
        value={props.publicKey}
        onChange={(e) => props.onPublic(e.target.value)}
        autoComplete="off"
        spellCheck={false}
        error={props.publicError}
      />
      <Input
        label="Secret key"
        type="password"
        placeholder={props.view.hasSecretKey ? `Saved: ${props.view.secretKeyHint}` : `sk_${prefix}_…`}
        value={props.secretKey}
        onChange={(e) => props.onSecret(e.target.value)}
        autoComplete="new-password"
        spellCheck={false}
        error={props.secretError}
        hint={props.view.hasSecretKey ? "Leave empty to keep the saved key." : undefined}
      />
      <div className="flex flex-wrap gap-2">
        <Button type="button" variant="secondary" size="sm" onClick={props.onTest} loading={props.testing} disabled={!props.view.hasSecretKey}>
          <PlugZap className="size-4" aria-hidden />
          Test connection
        </Button>
        {props.view.hasSecretKey && (
          <Button type="button" variant="ghost" size="sm" onClick={props.onRemove} className="text-danger hover:bg-danger-50">
            Remove {prefix} keys
          </Button>
        )}
      </div>
    </div>
  );
}
