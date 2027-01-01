import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Plus, Save, Trash2 } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { useToast } from "../../components/kit";
import { Alert, Button, Card, Input, Select, Spinner, Toggle } from "../../components/ui";
import { errorMessage, get, put } from "../../lib/api";
import { date } from "../../lib/format";

interface Item { kind: string; name: string; message: string; enabled: boolean; onDate: string | null; needsDate: boolean; nextDate: string | null }
interface View {
  sendHour: number; hours: number[]; items: Item[];
  reach: { reachable: number; withBirthday: number; optedOut: number; customers: number };
  birthdays: { id: number; name: string; phone: string | null; next: string }[];
  runs: { greetingKey: string; runDate: string; recipients: number }[];
}

/** Birthday wishes and seasonal greetings that prepare themselves on the day. */
export function Greetings({ gateway, onSetup }: { gateway: boolean; onSetup?: () => void }) {
  const view = useQuery({ queryKey: ["whatsapp-greetings"], queryFn: () => get<View>("/api/whatsapp/greetings"), refetchOnWindowFocus: false });
  if (view.isLoading) return <Spinner />;
  if (view.error) return <Alert tone="error">{errorMessage(view.error)}</Alert>;
  return view.data ? <Editor key={view.dataUpdatedAt} view={view.data} gateway={gateway} onSetup={onSetup} /> : null;
}

function Editor({ view, gateway, onSetup }: { view: View; gateway: boolean; onSetup?: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [items, setItems] = useState(view.items);
  const [hour, setHour] = useState(view.sendHour);
  const change = (i: number, patch: Partial<Item>) => setItems((l) => l.map((x, j) => (j === i ? { ...x, ...patch } : x)));
  const save = useMutation({
    mutationFn: () => put<View>("/api/whatsapp/greetings", { sendHour: hour, items: items.map(({ kind, name, message, enabled, onDate }) => ({ kind, name, message, enabled, onDate: onDate || null })) }),
    onSuccess: (v) => { qc.setQueryData(["whatsapp-greetings"], v); toast({ tone: "success", title: "Greetings saved" }); },
  });
  const dirty = hour !== view.sendHour || JSON.stringify(items) !== JSON.stringify(view.items);
  const two = (h: number) => `${String(h).padStart(2, "0")}:00`;
  return (
    <div className="grid gap-6 xl:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)]">
      <div className="space-y-4">
        {gateway ? <Alert tone="success" title="Sent for you">On the day, messages go out from your WhatsApp number without anybody pressing send.</Alert> : (
          <Alert tone="warning" title="You still press send">
            On the day the messages are written for you and you get a notification; open it and press send for each customer. To have them sent without pressing anything, link your WhatsApp number through a gateway.
            {onSetup && <> <button className="font-semibold underline" onClick={onSetup}>Connect a gateway under Setup</button></>}
          </Alert>
        )}
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        {items.map((g, i) => (
          <Card key={`${g.kind}-${i}`}>
            <div className="flex items-start justify-between gap-3">
              <div className="flex-1"><Toggle checked={g.enabled} onChange={(v) => change(i, { enabled: v })} label={g.kind === "CUSTOM" ? g.name || "Your own day" : g.name}
                description={g.kind === "BIRTHDAY" ? `Sent to each customer on their birthday. ${view.reach.withBirthday} of ${view.reach.customers} customers have one saved.`
                  : g.needsDate ? (g.kind === "CUSTOM" ? "Sent once, on the date you choose." : "Follows the moon: enter the date each year when it is announced.")
                  : g.nextDate ? `Next: ${date(g.nextDate)}` : undefined} /></div>
              {g.kind === "CUSTOM" && <button type="button" aria-label={`Remove ${g.name || "this day"}`} className="rounded-lg p-1.5 text-slate hover:text-danger" onClick={() => setItems((l) => l.filter((_, j) => j !== i))}><Trash2 className="size-4" /></button>}
            </div>
            {(g.enabled || g.kind === "CUSTOM") && (
              <div className="mt-4 space-y-3">
                {g.needsDate && <div className="grid gap-3 sm:grid-cols-2">
                  {g.kind === "CUSTOM" && <Input label="Name" value={g.name} maxLength={100} onChange={(e) => change(i, { name: e.target.value })} placeholder="e.g. Shop anniversary" />}
                  <Input label="Date" type="date" value={g.onDate ?? ""} onChange={(e) => change(i, { onDate: e.target.value || null })} />
                </div>}
                <textarea className="input min-h-24" aria-label={`Message for ${g.name || "your own day"}`} value={g.message} maxLength={2000} onChange={(e) => change(i, { message: e.target.value })} />
              </div>
            )}
          </Card>
        ))}
        <Button variant="secondary" onClick={() => setItems((l) => [...l, { kind: "CUSTOM", name: "", message: "Hello {name}, ", enabled: true, onDate: null, needsDate: true, nextDate: null }])}><Plus className="size-4" />Add your own day</Button>
        <p className="text-xs text-slate">{"{name}"}, {"{first_name}"}, {"{business}"} and {"{month}"} are replaced in each message.</p>
      </div>
      <div className="space-y-4">
        <Card title="When to send">
          <Select label="Time" value={hour} onChange={(e) => setHour(Number(e.target.value))} hint="If today is one of these days and the time has passed, it goes out a few minutes after you save.">
            {view.hours.map((h) => <option key={h} value={h}>{two(h)}</option>)}
          </Select>
          <p className="mt-3 text-sm text-slate">Seasonal greetings reach <strong className="text-navy">{view.reach.reachable}</strong> active customer{view.reach.reachable === 1 ? "" : "s"} with a phone number.{view.reach.optedOut > 0 && ` ${view.reach.optedOut} asked not to get greetings.`}</p>
          <Button className="mt-4 w-full" loading={save.isPending} disabled={!dirty} onClick={() => save.mutate()}><Save className="size-4" />Save greetings</Button>
        </Card>
        <Card title="Birthdays in the next 30 days" description="Add birthdays on each customer's page.">
          {view.birthdays.length === 0 ? <p className="text-sm text-slate">None. Open <Link className="font-semibold text-emerald-600 underline" to="/app/customers">Customers</Link>, edit a customer and choose their birthday.</p> : (
            <ul className="divide-y divide-line text-sm">{view.birthdays.map((b) => (
              <li key={b.id} className="flex justify-between gap-3 py-2"><Link className="font-medium text-navy hover:underline" to={`/app/customers?id=${b.id}`}>{b.name}</Link><span className="text-slate">{b.phone ? date(b.next) : "No phone number"}</span></li>
            ))}</ul>
          )}
        </Card>
      </div>
    </div>
  );
}
