import { useMutation, useQuery } from "@tanstack/react-query";
import { CheckCircle2, ChevronLeft, FileText } from "lucide-react";
import { useEffect, useId, useState, type ReactNode } from "react";
import { Link, useParams } from "react-router-dom";
import { Alert, Button, Field, Input, Spinner } from "../../components/ui";
import { ApiError, errorMessage, get, upload } from "../../lib/api";
import { date } from "../../lib/format";
import { EMPLOYMENT } from "../hospital/recruitment/words";

/** The hospital's open jobs and the form to apply. No sign-in. */
interface Job { slug: string; title: string; employmentType: string; positions: number; location: string | null; pay: string | null; closesOn: string | null; summary: string | null; minYears: number; branchName: string; departmentName: string | null }
interface Advert { hospital: string; careersSlug: string | null; job: Job & { duties: string | null; benefits: string | null; requirements: { name: string; must: boolean }[] } }

function Shell({ title, hospital, children }: { title?: string; hospital?: string; children: ReactNode }) {
  useEffect(() => { if (title) document.title = title; }, [title]);
  return <div className="theme-hospital min-h-dvh bg-cloud pb-16 text-charcoal"><header className="border-b border-line bg-white"><p className="mx-auto max-w-3xl px-4 py-4 font-display text-xl font-extrabold text-navy">{hospital ?? " "}</p></header><main className="mx-auto max-w-3xl px-4 py-6 sm:py-8">{children}</main></div>;
}
function Missing({ error }: { error: unknown }) {
  const gone = error instanceof ApiError && error.status === 404;
  return <Shell title="Jobs"><Alert tone="error" title={gone ? "This page is not available" : undefined}>{gone ? "The job may have closed. Please contact the hospital." : errorMessage(error)}</Alert></Shell>;
}
const line = (j: Job) => [j.departmentName, EMPLOYMENT[j.employmentType], j.location || j.branchName].filter(Boolean).join(" · ");

export function CareersPage() {
  const { slug = "" } = useParams();
  const q = useQuery({ queryKey: ["careers", slug], queryFn: () => get<{ hospital: string; jobs: Job[] }>(`/api/public/careers/${slug}`) });
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!q.data) return <Missing error={q.error} />;
  const { hospital, jobs } = q.data;
  return (
    <Shell hospital={hospital} title={`Jobs at ${hospital}`}>
      <h1 className="text-3xl font-extrabold tracking-tight">Work with us</h1>
      {!jobs.length ? <p className="mt-3 text-slate">There are no open jobs now.</p> : <ul className="mt-6 flex flex-col gap-3">{jobs.map((j) => <li key={j.slug}><Link to={`/jobs/${j.slug}`} className="block rounded-2xl bg-white p-5 ring-1 ring-line transition hover:ring-2 hover:ring-emerald"><h2 className="text-lg font-bold text-navy">{j.title}</h2><p className="mt-0.5 text-sm text-slate">{line(j)}</p>{j.summary && <p className="mt-2 line-clamp-2">{j.summary}</p>}{j.closesOn && <p className="mt-2 text-sm text-slate">Apply by {date(j.closesOn)}</p>}</Link></li>)}</ul>}
    </Shell>
  );
}

const lines = (t: string) => t.split("\n").map((x) => x.replace(/^[-•*]\s*/, "").trim()).filter(Boolean);
function Part({ title, text }: { title: string; text: string }) {
  const l = lines(text);
  return <section><h2 className="text-lg font-bold text-navy">{title}</h2>{l.length > 1 ? <ul className="mt-2 flex list-disc flex-col gap-1.5 pl-5">{l.map((x, i) => <li key={i}>{x}</li>)}</ul> : <p className="mt-2">{text}</p>}</section>;
}

export function JobPage() {
  const { slug = "" } = useParams();
  const q = useQuery({ queryKey: ["job", slug], queryFn: () => get<Advert>(`/api/public/jobs/${slug}`) });
  const [f, setF] = useState({ fullName: "", email: "", phone: "", years: "", note: "", website: "" });
  const [cv, setCv] = useState<File | null>(null);
  const [consent, setConsent] = useState(false);
  const id = useId();
  const send = useMutation({ mutationFn: () => upload<{ reference: string }>(`/api/public/jobs/${slug}/apply`, cv!, "file", "user", { fullName: f.fullName.trim(), email: f.email.trim(), phone: f.phone.trim(), consent: String(consent), website: f.website, ...(f.years && { years: f.years }), ...(f.note.trim() && { note: f.note.trim() }) }), onSuccess: () => window.scrollTo({ top: 0 }) });
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!q.data) return <Missing error={q.error} />;
  const { hospital, careersSlug, job: j } = q.data;
  const all = careersSlug && <Link to={`/careers/${careersSlug}`} className="inline-flex min-h-10 items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline"><ChevronLeft className="size-4" aria-hidden />All jobs</Link>;
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const wrong = cv && (!/\.(pdf|docx)$/i.test(cv.name) ? "Choose a PDF or Word (.docx) file." : cv.size > 4_000_000 ? "The file is too large. The limit is 4 MB." : undefined);
  const must = j.requirements.filter((r) => r.must), helpful = j.requirements.filter((r) => !r.must);
  if (send.data) return <Shell hospital={hospital} title={j.title}><div className="rounded-2xl bg-white p-6 text-center ring-1 ring-line sm:p-10"><CheckCircle2 className="mx-auto size-12 text-emerald" aria-hidden /><h1 className="mt-3 text-2xl font-extrabold">Your application is in</h1><p className="mt-2">{hospital} will contact you if you are invited to an interview for {j.title}.</p><p className="mt-4 text-sm text-slate">Your reference</p><p className="num text-xl font-bold text-navy">{send.data.reference}</p><div className="mt-5">{all}</div></div></Shell>;
  return (
    <Shell hospital={hospital} title={`${j.title}, ${hospital}`}>
      {all}
      <h1 className="mt-1 text-3xl font-extrabold tracking-tight">{j.title}</h1>
      <p className="mt-1.5 text-slate">{line(j)}</p>
      <p className="mt-1 text-slate">{[j.pay, j.positions > 1 && `${j.positions} places`, j.closesOn && `Apply by ${date(j.closesOn)}`].filter(Boolean).join(" · ")}</p>
      <a href="#apply" className="mt-4 inline-flex min-h-11 items-center rounded-xl bg-emerald px-5 font-bold text-white hover:bg-emerald-600">Apply</a>
      <div className="mt-6 flex flex-col gap-6 rounded-2xl bg-white p-5 ring-1 ring-line sm:p-7">
        {j.summary && <Part title="About the job" text={j.summary} />}
        {j.duties && <Part title="What you will do" text={j.duties} />}
        {(must.length > 0 || j.minYears > 0) && <section><h2 className="text-lg font-bold text-navy">What you need</h2><ul className="mt-2 flex list-disc flex-col gap-1.5 pl-5">{must.map((r) => <li key={r.name}>{r.name}</li>)}{j.minYears > 0 && <li>At least {j.minYears} {j.minYears === 1 ? "year" : "years"} of experience</li>}</ul></section>}
        {helpful.length > 0 && <section><h2 className="text-lg font-bold text-navy">Helpful to have</h2><ul className="mt-2 flex list-disc flex-col gap-1.5 pl-5">{helpful.map((r) => <li key={r.name}>{r.name}</li>)}</ul></section>}
        {j.benefits && <Part title="What we offer" text={j.benefits} />}
      </div>
      <form id="apply" className="mt-6 flex scroll-mt-4 flex-col gap-4 rounded-2xl bg-white p-5 ring-1 ring-line sm:p-7" onSubmit={(e) => { e.preventDefault(); if (cv && !wrong && consent) send.mutate(); }}>
        <h2 className="text-xl font-extrabold text-navy">Apply for this job</h2>
        <Input label="Full name" required maxLength={160} autoComplete="name" value={f.fullName} onChange={set("fullName")} />
        <div className="grid gap-4 sm:grid-cols-2"><Input label="Email" type="email" required maxLength={190} autoComplete="email" value={f.email} onChange={set("email")} /><Input label="Phone" type="tel" required pattern="[0-9+() \-]{7,40}" title="Use a phone number" autoComplete="tel" value={f.phone} onChange={set("phone")} /></div>
        <Field label="Your CV" htmlFor={`${id}cv`} error={wrong || undefined} hint="PDF or Word (.docx), up to 4 MB. A CV saved from Word can be read; a photo of one cannot.">
          <label className="flex cursor-pointer items-center gap-3 rounded-xl border-2 border-dashed border-line p-4 hover:border-emerald focus-within:border-emerald"><FileText className="size-6 shrink-0 text-emerald" aria-hidden /><span className="min-w-0 truncate font-semibold text-navy">{cv?.name ?? "Choose your CV"}</span><input id={`${id}cv`} type="file" required accept=".pdf,.docx" className="sr-only" onChange={(e) => setCv(e.target.files?.[0] ?? null)} /></label>
        </Field>
        <Input label="Years of experience in this kind of work (optional)" type="number" min={0} max={60} step={0.5} value={f.years} onChange={set("years")} />
        <Field label="Why you would like this job (optional)" htmlFor={`${id}n`}><textarea id={`${id}n`} rows={4} maxLength={4000} className="input" value={f.note} onChange={set("note")} /></Field>
        <div className="absolute -left-[9999px]" aria-hidden><label>Website<input tabIndex={-1} autoComplete="off" value={f.website} onChange={set("website")} /></label></div>
        <label className="flex items-start gap-3 text-sm"><input type="checkbox" required className="mt-0.5 size-5 accent-[var(--color-emerald)]" checked={consent} onChange={(e) => setConsent(e.target.checked)} /><span>{hospital} may keep my details and CV to consider me for this job. The CV is compared with the needs listed above by computer, and people make the decision. I can ask for my details to be removed.</span></label>
        {send.error && <Alert tone="error">{errorMessage(send.error)}</Alert>}
        <Button type="submit" size="lg" disabled={!cv || !!wrong || !consent} loading={send.isPending}>Send my application</Button>
      </form>
    </Shell>
  );
}
