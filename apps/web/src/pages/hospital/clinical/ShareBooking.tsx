import { useQueryClient } from "@tanstack/react-query";
import { Copy, Download, ExternalLink } from "lucide-react";
import { useRef, useState } from "react";
import { Tabs, useToast } from "../../../components/kit";
import { Alert, Button, Dialog, Input, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { useUserSession } from "../../../lib/session";
import { Combobox, Pick, useH, useSave } from "../kit";
import { useDoctors, useSetup } from "./booking";
import { QrView } from "./shared";

export interface LinkRow { id: number; slug: string; name: string; specialtyId: number | null; doctorId: number | null; specialtyName: string | null; doctorName: string | null; heading: string | null; message: string | null; expiresOn: string | null; status: string; booked: number; createdAt: string }
type Where = "LINK" | "WEBSITE" | "SOCIAL";

const safe = (s: string) => s.replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;");

export function CopyText({ label, text, open, rows }: { label: string; text: string; open?: boolean; rows?: number }) {
  const toast = useToast();
  const copy = () => navigator.clipboard.writeText(text).then(() => toast({ tone: "success", title: "Copied" }), () => toast({ tone: "error", title: "Could not copy. Select the text and copy it." }));
  return (
    <div>
      <p className="label">{label}</p>
      <div className="flex items-start gap-2">
        {rows ? <textarea readOnly rows={rows} className="input num min-w-0 flex-1 text-sm" aria-label={label} value={text} onFocus={(e) => e.target.select()} /> : <input readOnly className="input num min-w-0 flex-1 text-sm" aria-label={label} value={text} onFocus={(e) => e.target.select()} />}
        <Button variant="secondary" aria-label={`Copy: ${label}`} onClick={copy}><Copy className="size-4" aria-hidden /></Button>
        {open && <a href={text} target="_blank" rel="noreferrer" aria-label="Open the page" className="inline-flex size-11 items-center justify-center rounded-xl ring-1 ring-line hover:bg-cloud"><ExternalLink className="size-4" aria-hidden /></a>}
      </div>
    </div>
  );
}

/** The booking page's address, ready for a website, a post or a poster. For the owner and administrators. */
export function ShareBooking({ first, onClose }: { first?: LinkRow; onClose: () => void }) {
  const { me } = useUserSession();
  const qc = useQueryClient();
  const q = useH<LinkRow[]>("/appointments/links");
  const setup = useSetup(), doctors = useDoctors();
  const on = (q.data ?? []).filter((l) => l.status === "ACTIVE");
  const [chosen, setChosen] = useState(first ? String(first.id) : "");
  const [adding, setAdding] = useState(false);
  const [who, setWho] = useState({ kind: "ALL", specialtyId: "", doctorId: "", name: "" });
  const [where, setWhere] = useState<Where>("LINK");
  const box = useRef<HTMLDivElement>(null);
  const link = on.find((l) => String(l.id) === chosen) ?? on[0];
  const hospital = me?.organisation?.name ?? "our hospital";
  const online = (doctors.data ?? []).filter((d) => d.publicBooking);
  const specialty = setup.data?.specialties.find((s) => String(s.id) === who.specialtyId), doctor = online.find((d) => String(d.id) === who.doctorId);
  const name = who.name.trim() || (who.kind === "DOCTOR" ? doctor?.displayName : who.kind === "SPECIALTY" ? specialty?.name : "Online booking") || "";
  const make = useSave<void, number>(() => ({ path: "/appointments/links", body: { name, specialtyId: who.kind === "SPECIALTY" ? Number(who.specialtyId) : null, doctorId: who.kind === "DOCTOR" ? Number(who.doctorId) : null, heading: null, message: null, expiresOn: null, status: "ACTIVE" } }),
    { say: "Booking link made", quiet: true, then: (id) => { void qc.invalidateQueries({ queryKey: ["hospital"] }); setChosen(String(id)); setAdding(false); } });
  const creating = adding || (q.data && !on.length);
  const url = link ? `${location.origin}/book/${link.slug}` : "";
  const words = `Book your visit to ${link?.doctorName ? `${link.doctorName} at ` : ""}${hospital} online. Choose your doctor, the day and the time that suit you, and see at once what is free.\n\n${url}`;
  const share = (base: string, params: Record<string, string>) => `${base}?${new URLSearchParams(params).toString()}`;
  const places: [string, string][] = [["WhatsApp", share("https://wa.me/", { text: words })], ["Facebook", share("https://www.facebook.com/sharer/sharer.php", { u: url })], ["X", share("https://twitter.com/intent/tweet", { text: words })], ["LinkedIn", share("https://www.linkedin.com/sharing/share-offsite/", { url })], ["Email", `mailto:?subject=${encodeURIComponent(`Book a visit to ${hospital}`)}&body=${encodeURIComponent(words)}`]];
  const poster = () => {
    const svg = box.current?.querySelector("svg");
    if (!svg) return;
    const image = new Image();
    image.onload = () => {
      const c = document.createElement("canvas"); c.width = c.height = 1200;
      const g = c.getContext("2d")!; g.fillStyle = "#fff"; g.fillRect(0, 0, 1200, 1200); g.imageSmoothingEnabled = false; g.drawImage(image, 0, 0, 1200, 1200);
      const a = document.createElement("a"); a.href = c.toDataURL("image/png"); a.download = "booking-qr-code.png"; a.click();
    };
    const copy = svg.cloneNode(true) as SVGElement; copy.setAttribute("xmlns", "http://www.w3.org/2000/svg"); copy.setAttribute("width", "1200"); copy.setAttribute("height", "1200");
    image.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(new XMLSerializer().serializeToString(copy))}`;
  };
  return (
    <Dialog open onClose={onClose} size="xl" title={creating ? "Make a booking link" : "Share your booking page"}
      footer={creating ? <>{on.length > 0 && <Button variant="secondary" onClick={() => setAdding(false)}>Back</Button>}<Button loading={make.isPending} disabled={!name || (who.kind === "SPECIALTY" && !who.specialtyId) || (who.kind === "DOCTOR" && !who.doctorId)} onClick={() => make.mutate()}>Make the link</Button></> : <Button variant="secondary" onClick={() => setAdding(true)}>Make another link</Button>}>
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : creating ? (
        <div className="flex flex-col gap-5">
          <p className="text-sm text-slate">Patients open this link without signing in. They see only the doctors who take online bookings and the times that are free.</p>
          {!online.length && doctors.data && <Alert tone="warning">No doctor takes online bookings yet. Turn it on for each doctor under Doctors' schedules.</Alert>}
          <div><p className="label">Who can be booked with it</p><div className="grid gap-2 sm:grid-cols-3">{([["ALL", "Every doctor"], ["SPECIALTY", "One specialty"], ["DOCTOR", "One doctor"]] as const).map(([k, l]) => <button key={k} type="button" aria-pressed={who.kind === k} onClick={() => setWho({ ...who, kind: k })} className={`rounded-xl border-2 px-4 py-3 text-left font-semibold ${who.kind === k ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line text-navy"}`}>{l}</button>)}</div></div>
          {who.kind === "SPECIALTY" && <Combobox wide label="Specialty" all="Choose a specialty" value={who.specialtyId} options={(setup.data?.specialties ?? []).filter((s) => s.status === "ACTIVE").map((s) => ({ id: s.id, label: s.name }))} onChange={(specialtyId) => setWho({ ...who, specialtyId })} />}
          {who.kind === "DOCTOR" && <Combobox wide label="Doctor" all="Choose a doctor" value={who.doctorId} options={online.map((d) => ({ id: d.id, label: d.displayName, note: d.specialtyName }))} onChange={(doctorId) => setWho({ ...who, doctorId })} />}
          <Input label="Name for your own list (optional)" maxLength={120} placeholder={name || "Hospital website"} value={who.name} onChange={(e) => setWho({ ...who, name: e.target.value })} hint="Use one link for each place you post it, and you will see how many bookings each one brings." />
          {make.error && <Alert tone="error">{errorMessage(make.error)}</Alert>}
        </div>
      ) : link && (
        <div className="flex flex-col gap-5">
          {on.length > 1 && <Pick label="Link" value={String(link.id)} onChange={setChosen} options={on.map((l) => [l.id, `${l.name} (${l.booked} booked)`])} />}
          <Tabs value={where} onChange={setWhere} tabs={[{ value: "LINK", label: "Link and QR code" }, { value: "WEBSITE", label: "Your website" }, { value: "SOCIAL", label: "Social media" }]} />
          <div className="grid items-start gap-6 lg:grid-cols-[1fr_300px]">
            <div className="flex min-w-0 flex-col gap-5">
              {where === "LINK" && <><CopyText label="Booking address" text={url} open /><div className="flex flex-wrap items-center gap-5"><div ref={box} className="rounded-xl bg-white p-2 ring-1 ring-line"><QrView text={url} className="size-40" /></div><div className="flex max-w-56 flex-col items-start gap-3 text-sm"><p>Print it at reception or on a flyer. Patients point their phone camera at it to book.</p><Button size="sm" variant="secondary" onClick={poster}><Download className="size-4" aria-hidden />Download the picture</Button></div></div></>}
              {where === "WEBSITE" && <><CopyText rows={4} label="The whole form on your page" text={`<iframe src="${safe(url)}" title="Book a visit" loading="lazy" style="width:100%;height:1100px;border:0;border-radius:16px"></iframe>`} /><CopyText rows={4} label="Only a button that opens the form" text={`<a href="${safe(url)}" target="_blank" rel="noopener" style="display:inline-block;padding:14px 26px;border-radius:12px;background:#0b8a94;color:#ffffff;font-weight:700;font-family:sans-serif;text-decoration:none">Book a visit</a>`} /><p className="text-sm text-slate">Paste one of these where you want it on your website. In WordPress, add a Custom HTML block.</p></>}
              {where === "SOCIAL" && <><CopyText rows={6} label="Words for your post" text={words} /><div className="flex flex-wrap gap-2">{places.map(([l, href]) => <a key={l} href={href} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-10 items-center rounded-xl bg-white px-4 text-sm font-semibold text-navy ring-1 ring-line hover:bg-cloud">{l}</a>)}</div><p className="text-sm text-slate">For Instagram and TikTok, put the address in your profile, because links in posts there cannot be tapped.</p></>}
            </div>
            <div className="hidden lg:block"><p className="label">What patients see</p><div className="h-[440px] overflow-hidden rounded-2xl ring-1 ring-line"><iframe src={`/book/${link.slug}`} title="Booking page" className="h-[733px] w-[500px] origin-top-left scale-[0.6] border-0" /></div></div>
          </div>
        </div>
      )}
    </Dialog>
  );
}
