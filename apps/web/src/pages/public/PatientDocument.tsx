import { useMutation, useQuery } from "@tanstack/react-query";
import { FileText } from "lucide-react";
import { useEffect, useState } from "react";
import { useParams } from "react-router-dom";
import { Alert, Button, Input, Spinner } from "../../components/ui";
import { api, ApiError, errorMessage, get } from "../../lib/api";

interface Gate { hospital: string; phone: string | null; colour: string | null; asks: "BIRTH" | "PHONE"; locked: boolean }
interface Answer { ok: boolean; left?: number; name?: string; pdf?: string }

/** A patient's result or receipt from a WhatsApp link. Until the answer is right it shows the hospital's name and nothing else. */
export default function PatientDocument() {
  const { token } = useParams();
  const gate = useQuery({ queryKey: ["document", token], queryFn: () => get<Gate>(`/api/public/document/${token}`), retry: false });
  const [v, setV] = useState(""), [file, setFile] = useState<{ url: string; name: string } | null>(null);
  const open = useMutation({
    mutationFn: () => api<Answer>("POST", `/api/public/document/${token}`, { body: { answer: v } }),
    onSuccess: (r) => { if (r.ok && r.pdf) setFile({ url: URL.createObjectURL(new Blob([Uint8Array.from(atob(r.pdf), (c) => c.charCodeAt(0))], { type: "application/pdf" })), name: r.name ?? "document.pdf" }); },
  });
  const g = gate.data;
  useEffect(() => {
    document.title = g ? `Your document, ${g.hospital}` : "Your document";
    const tag = Object.assign(document.createElement("meta"), { name: "robots", content: "noindex" });
    document.head.append(tag);
    return () => tag.remove();
  }, [g]);
  const wrong = open.data && !open.data.ok, locked = g?.locked || (wrong && !open.data?.left);
  return (
    <div className="theme-hospital min-h-dvh bg-cloud text-charcoal">
      <header className="border-b border-line bg-white"><p className="mx-auto max-w-md px-4 py-4 font-display text-xl font-extrabold text-navy">{g?.hospital ?? " "}</p></header>
      <main className="mx-auto max-w-md px-4 py-8">
        {gate.isLoading ? <Spinner /> : !g ? <Alert tone="error" title={gate.error instanceof ApiError && gate.error.status === 404 ? "This link has ended" : undefined}>{gate.error instanceof ApiError && gate.error.status === 404 ? "Ask the hospital to send it again." : errorMessage(gate.error)}</Alert> : locked ? <Alert tone="error" title="This link is closed">There were too many wrong answers. Ask the hospital to send it again{g.phone ? `, on ${g.phone}` : ""}.</Alert> : file ? (
          <div className="card flex flex-col items-start gap-4 p-5"><FileText className="size-8 text-emerald" aria-hidden /><div><h1 className="text-xl font-bold">Your document is ready</h1><p className="mt-1 text-sm text-slate">Save it now. It is private to you.</p></div><div className="flex flex-wrap gap-2"><a className="inline-flex min-h-11 items-center rounded-xl bg-emerald px-5 font-semibold text-white" href={file.url} download={file.name}>Save PDF</a><a className="inline-flex min-h-11 items-center rounded-xl px-5 font-semibold text-navy ring-1 ring-line" href={file.url} target="_blank" rel="noreferrer">Open</a></div></div>
        ) : (
          <form className="card flex flex-col gap-4 p-5" onSubmit={(e) => { e.preventDefault(); open.mutate(); }}>
            <h1 className="text-xl font-bold">Open your document</h1>
            {g.asks === "BIRTH" ? <Input label="Patient's date of birth" type="date" required value={v} onChange={(e) => setV(e.target.value)} /> : <Input label="Last 4 digits of the patient's phone number" inputMode="numeric" maxLength={4} pattern="[0-9]{4}" required value={v} onChange={(e) => setV(e.target.value)} />}
            {wrong && <Alert tone="error">That does not match our record. You can try {open.data!.left} more time{open.data!.left === 1 ? "" : "s"}.</Alert>}{open.error && <Alert tone="error">{errorMessage(open.error)}</Alert>}
            <Button type="submit" size="lg" loading={open.isPending}>Open</Button>
          </form>
        )}
      </main>
    </div>
  );
}
