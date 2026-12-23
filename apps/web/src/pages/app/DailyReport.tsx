import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Mail, Send } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { useCan, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, Toggle } from "../../components/ui";
import { errorMessage, get, post, put } from "../../lib/api";
import { date, dateTime } from "../../lib/format";
import { useUserSession } from "../../lib/session";

interface Section {
  title: string;
  figures: { label: string; value: string; attention: boolean }[];
  lists: { title: string; items: string[]; more: number }[];
}
interface View {
  report: { date: string; organisation: string; sections: Section[] };
  schedule: { enabled: boolean; sendHour: number };
  hours: number[];
  recipients: { name: string; emailAddress: string; email: boolean }[];
  sends: { id: number; reportDate: string; scheduled: boolean; sentByName: string | null; recipients: number; createdAt: string }[];
  emailOn: boolean;
}

const hour = (h: number) => `${String(h).padStart(2, "0")}:00`;

/** The same page in both products. What is on it comes from the server, exactly as it is emailed. */
export function DailyReport() {
  const [params, setParams] = useSearchParams();
  const { me } = useUserSession();
  const can = useCan();
  const toast = useToast();
  const qc = useQueryClient();
  const [sending, setSending] = useState(false);
  const day = params.get("date") ?? "";
  const root = me?.product === "HOSPITAL" ? "/hospital" : "/app";
  const q = useQuery({ queryKey: ["daily-report", day], queryFn: () => get<View>(`/api/daily-report${day ? `?date=${day}` : ""}`) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["daily-report"] });
  const save = useMutation({
    mutationFn: (s: View["schedule"]) => put("/api/daily-report/schedule", s),
    onSuccess: () => { refresh(); toast({ tone: "success", title: "Schedule saved" }); },
    onError: (e) => toast({ tone: "error", title: "Not saved", body: errorMessage(e) }),
  });
  const send = useMutation({
    mutationFn: (onlyMe: boolean) => post<{ emails: number }>("/api/daily-report/send", { date: d?.report.date, onlyMe }),
    onSuccess: (r) => { refresh(); setSending(false); toast({ tone: "success", title: r.emails === 1 ? "Report queued for 1 person" : `Report queued for ${r.emails} people` }); },
  });
  const d = q.data;
  if (q.isLoading) return <Spinner />;
  if (!d) return <><PageHeader title="Daily report" /><Alert tone="error">{errorMessage(q.error)}</Alert></>;
  const mailed = d.recipients.filter((r) => r.email);
  const s = d.schedule;
  return (
    <>
      <PageHeader title="Daily report" description={`${d.report.organisation}, ${date(d.report.date)}`}
        actions={<><div className="w-44"><Input label="Day" type="date" value={d.report.date} onChange={(e) => e.target.value && setParams({ date: e.target.value }, { replace: true })} /></div><Button onClick={() => { send.reset(); setSending(true); }}><Send className="size-4" aria-hidden />Send now</Button></>} />
      <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_20rem]">
        <div className="flex flex-col gap-6">
          {d.report.sections.map((x) => (
            <Card key={x.title} title={x.title}>
              <dl className="grid grid-cols-2 gap-x-6 gap-y-4 sm:grid-cols-3">
                {x.figures.map((f) => <div key={f.label}><dt className="text-sm text-slate">{f.label}</dt><dd className={clsx("num font-display text-xl font-extrabold", f.attention ? "text-danger" : "text-navy")}>{f.value}</dd></div>)}
              </dl>
              {x.lists.map((l) => (
                <div key={l.title} className="mt-5 border-t border-line pt-4">
                  <h3 className="mb-1.5 text-sm font-bold">{l.title}</h3>
                  <ul className="flex flex-col gap-1 text-sm">{l.items.map((i, n) => <li key={n} className="break-words">{i}</li>)}{l.more > 0 && <li className="text-slate">and {l.more} more</li>}</ul>
                </div>
              ))}
            </Card>
          ))}
        </div>
        <div className="flex flex-col gap-6">
          <Card title="Sent every day">
            <div className="flex flex-col gap-4">
              <Toggle checked={s.enabled} disabled={!can("org.manage") || save.isPending} onChange={(enabled) => save.mutate({ ...s, enabled })} label="Email it automatically" />
              {s.enabled && <Select label="Time" value={s.sendHour} disabled={!can("org.manage") || save.isPending} onChange={(e) => save.mutate({ ...s, sendHour: Number(e.target.value) })} hint={s.sendHour < 12 ? "The morning report covers the day before. It can arrive up to an hour later." : "It can arrive up to an hour later."}>
                {d.hours.map((h) => <option key={h} value={h}>{hour(h)}</option>)}
              </Select>}
              {!d.emailOn && <Alert tone="warning">Emails are not sent from this account. The report still appears here and in notifications.</Alert>}
            </div>
          </Card>
          <Card title="Who gets it" description="Owners, and people who can see the audit trail, the money and every branch.">
            <ul className="flex flex-col gap-3 text-sm">
              {d.recipients.map((r) => <li key={r.emailAddress} className="flex items-start justify-between gap-2"><span className="min-w-0"><b className="block text-navy">{r.name}</b><span className="break-all text-slate">{r.emailAddress}</span></span>{!r.email && <Badge>In the app only</Badge>}</li>)}
            </ul>
            <Link to={`${root}/notifications`} className="mt-4 inline-block text-sm font-semibold text-emerald-600 hover:underline">Change what I receive</Link>
          </Card>
          <Card title="Sent before">
            {d.sends.length === 0 ? <p className="text-sm text-slate">No report has been sent yet.</p> : (
              <ul className="flex flex-col gap-3 text-sm">
                {d.sends.map((x) => <li key={x.id}><button className="font-semibold text-navy hover:underline" onClick={() => setParams({ date: x.reportDate })}>{date(x.reportDate)}</button><p className="text-slate">{x.scheduled ? "On schedule" : `By ${x.sentByName}`}, {x.recipients} {x.recipients === 1 ? "email" : "emails"}, {dateTime(x.createdAt)}</p></li>)}
              </ul>
            )}
          </Card>
        </div>
      </div>
      <Dialog open={sending} onClose={() => setSending(false)} title={`Send the report for ${date(d.report.date)}`}
        footer={<><Button variant="secondary" loading={send.isPending} onClick={() => send.mutate(true)}>Only to me</Button><Button loading={send.isPending} disabled={!mailed.length} onClick={() => send.mutate(false)}><Mail className="size-4" aria-hidden />Send to {mailed.length === 1 ? "1 person" : `${mailed.length} people`}</Button></>}>
        <p>It goes by email now, and appears in their notifications.</p>
        <ul className="mt-3 list-disc pl-5 text-sm">{mailed.map((r) => <li key={r.emailAddress}>{r.name}</li>)}</ul>
        {send.error && <div className="mt-4"><Alert tone="error">{errorMessage(send.error)}</Alert></div>}
      </Dialog>
    </>
  );
}
