import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Upload } from "lucide-react";
import { useRef, useState } from "react";
import { useToast } from "../../components/kit";
import { Alert, Button, Card, Field, Input, Select, Spinner } from "../../components/ui";
import { ApiError, api, errorMessage, get, upload, type Realm } from "../../lib/api";
import { brandStyle, usePrivateImage, type Branding } from "../../lib/branding";
import { HospitalMark } from "./HospitalMark";

/** The same editor for an organisation's own administrators and, with another address, for InventryPro. */
export function BrandingEditor({ root, realm = "user", name, onSaved }: { root: string; realm?: Realm; name: string; onSaved?: () => void }) {
  const q = useQuery({ queryKey: ["branding", root], queryFn: () => get<Branding>(root, realm) });
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return <Editor key={q.data.slug} start={q.data} root={root} realm={realm} name={name} onSaved={onSaved} />;
}

function Editor({ start, root, realm, name, onSaved }: { start: Branding; root: string; realm: Realm; name: string; onSaved?: () => void }) {
  const toast = useToast();
  const qc = useQueryClient();
  const [b, setB] = useState<Branding>({ ...start, primaryColour: start.primaryColour ?? "#0b2545", secondaryColour: start.secondaryColour ?? "#0b8a94", accentColour: start.accentColour ?? "#0b8a94", sidebarStyle: start.sidebarStyle ?? "DARK" });
  const [images, setImages] = useState({ logo: start.logoFileId, favicon: start.faviconFileId });
  const input = useRef<HTMLInputElement>(null);
  const which = useRef<"logo" | "favicon">("logo");
  const logo = usePrivateImage(images.logo ? `${root}/logo?v=${images.logo}` : null, realm);
  const icon = usePrivateImage(images.favicon ? `${root}/favicon?v=${images.favicon}` : null, realm);
  const done = (title: string, x?: Branding) => { if (x) setImages({ logo: x.logoFileId, favicon: x.faviconFileId }); qc.invalidateQueries({ queryKey: ["branding", root] }); onSaved?.(); toast({ tone: "success", title }); };
  const save = useMutation({ mutationFn: () => api<Branding>("PUT", root, { realm, body: b }), onSuccess: (x) => done("Branding saved", x) });
  const image = useMutation({ mutationFn: (f: File | null) => { if (f && f.size > 2 * 1024 * 1024) throw new ApiError(413, "TOO_LARGE", "Choose a picture of up to 2 MB."); return f ? upload<Branding>(`${root}/${which.current}`, f, "file", realm) : api<Branding>("DELETE", `${root}/${which.current}`, { realm }); }, onSuccess: (x) => done("Picture saved", x), onError: (e) => toast({ tone: "error", title: "Picture not saved", body: errorMessage(e) }) });
  const e = save.error instanceof ApiError ? save.error.fields : {};
  const text = (k: keyof Branding, label: string, more: object = {}) => <Input label={label} value={String(b[k] ?? "")} error={e[k]} onChange={(x) => setB({ ...b, [k]: x.target.value })} {...more} />;
  const colour = (k: "primaryColour" | "secondaryColour" | "accentColour", label: string) => <Field label={label} htmlFor={k} error={e[k]}><div className="flex gap-2"><input id={k} type="color" className="input h-11 w-14 shrink-0 p-1" value={b[k] ?? "#000000"} onChange={(x) => setB({ ...b, [k]: x.target.value })} /><input aria-label={`${label} code`} className="input num" maxLength={7} value={b[k] ?? ""} onChange={(x) => setB({ ...b, [k]: x.target.value })} /></div></Field>;
  const shown = b.displayName || name;
  const ok = [b.primaryColour, b.secondaryColour, b.accentColour].every((c) => /^#[0-9a-f]{6}$/i.test(c ?? ""));
  const side = b.sidebarStyle === "LIGHT" ? "border-r border-line bg-white text-navy" : b.sidebarStyle === "BRAND" ? "bg-emerald-600 text-white" : "bg-navy text-white";
  const mark = logo ? <img src={logo} alt="" className="size-8 rounded-md bg-white object-contain p-0.5" /> : <HospitalMark className="size-8" />;
  return (
    <div className="grid items-start gap-6 xl:grid-cols-[1.2fr_1fr]">
      <Card title="Branding">
        <form className="flex flex-col gap-5" onSubmit={(x) => { x.preventDefault(); save.mutate(); }}>
          <div className="grid gap-4 sm:grid-cols-2">
            {([["logo", "Logo", logo], ["favicon", "Browser icon", icon]] as const).map(([k, l, src]) => <div key={k}><p className="label">{l}</p><div className="flex items-center gap-3"><span className="flex size-14 shrink-0 items-center justify-center rounded-xl bg-cloud ring-1 ring-line">{src ? <img src={src} alt={`Current ${l.toLowerCase()}`} className="size-12 object-contain" /> : <HospitalMark className="size-9" />}</span><div className="flex flex-col items-start gap-1"><Button size="sm" type="button" variant="secondary" loading={image.isPending && which.current === k} onClick={() => { which.current = k; input.current?.click(); }}><Upload className="size-4" aria-hidden />Upload</Button>{src && <button type="button" className="text-xs font-semibold text-slate hover:text-danger" onClick={() => { which.current = k; image.mutate(null); }}>Remove</button>}</div></div></div>)}
            <input ref={input} type="file" accept="image/png,image/jpeg,image/webp" className="hidden" onChange={(x) => { const f = x.target.files?.[0]; if (f) image.mutate(f); x.target.value = ""; }} />
            {text("displayName", "Name shown", { placeholder: name })}{text("slug", "Sign-in address", { hint: `${location.host}/hospital/login/${b.slug}` })}
            {colour("primaryColour", "Main colour")}{colour("accentColour", "Button colour")}{colour("secondaryColour", "Sign-in page colour")}
            <Select label="Sidebar" value={b.sidebarStyle} onChange={(x) => setB({ ...b, sidebarStyle: x.target.value as Branding["sidebarStyle"] })}><option value="DARK">Main colour</option><option value="LIGHT">White</option><option value="BRAND">Button colour</option></Select>
            {text("loginHeading", "Sign-in heading")}{text("loginMessage", "Sign-in message")}{text("headerText", "Text in the top bar")}{text("footerText", "Text at the foot")}
            <div className="sm:col-span-2">{text("contactLine", "Contact line", { placeholder: "Help desk: +234 …" })}</div>
          </div>
          <p className="text-sm text-slate">Colours too pale to read are darkened a little on screen.</p>
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}<Button type="submit" className="self-start" loading={save.isPending} disabled={!ok}>Save branding</Button>
        </form>
      </Card>
      <div className="xl:sticky xl:top-20"><Card title="Preview">
        <div style={ok ? brandStyle(b) : undefined} className="flex flex-col gap-4" aria-hidden>
          <div className="flex h-56 overflow-hidden rounded-xl ring-1 ring-line"><div className={clsx("flex w-36 flex-col gap-2 p-3 text-xs", side)}><span className="mb-2 flex items-center gap-2 font-bold leading-tight">{mark}<span className="line-clamp-2">{shown}</span></span><span className={clsx("rounded-lg px-2 py-1.5 font-semibold", b.sidebarStyle === "DARK" ? "bg-emerald text-white" : b.sidebarStyle === "BRAND" ? "bg-white text-emerald-600" : "bg-emerald-50 text-emerald-600")}>Dashboard</span><span className="px-2 opacity-80">Attendance</span><span className="px-2 opacity-80">Staff</span></div>
            <div className="flex flex-1 flex-col bg-cloud"><p className="truncate border-b border-line bg-white px-3 py-2 text-xs text-slate">{b.headerText || " "}</p><div className="flex flex-1 flex-col gap-3 p-3"><p className="font-display font-extrabold text-navy">Dashboard</p><span className="self-start rounded-lg bg-emerald px-3 py-1.5 text-xs font-semibold text-white">Clock in</span></div><p className="truncate border-t border-line px-3 py-1.5 text-center text-[10px] text-slate">{b.footerText}</p></div></div>
          <div className="flex flex-col items-center gap-2 rounded-xl p-5 text-center text-white" style={{ background: brandStyle({ primaryColour: b.secondaryColour })["--color-navy" as never] }}>{mark}<p className="font-display font-extrabold">{b.loginHeading || shown}</p><p className="text-xs opacity-90">{b.loginMessage || "Sign in to continue."}</p></div>
        </div>
      </Card></div>
    </div>
  );
}
