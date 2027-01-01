import { Download, Plus } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { SearchBox, useCan, useDebounced, useToast } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, PageHeader, Spinner } from "../../../components/ui";
import { api, errorMessage } from "../../../lib/api";
import { date, dateTime } from "../../../lib/format";
import { bodyFrom, departmentOptions, Fields, H, List, query, saveFile, useDepartments, useH, useSave, valuesFrom, type F } from "../kit";

interface Doc {
  id: number; title: string; folder: string; description: string | null; audience: string; departmentId: number | null; departmentName: string | null; mustRead: boolean; reviewOn: string | null; versionNo: number; status: string; byName: string; versionAt: string; originalName: string; readIt: boolean; readers: number | null; meantFor?: number | null; people?: { id: number; fullName: string; departmentName: string | null; readAt: string | null }[];
  versions?: { versionNo: number; note: string | null; byName: string; createdAt: string; originalName: string }[];
}
const LIMIT = 4 * 1024 * 1024;

export function Library() {
  const can = useCan();
  const toast = useToast();
  const [q, setQ] = useState(""), [archived, setArchived] = useState(false), [folder, setFolder] = useState("");
  const list = useH<Doc[]>(`/library${query({ q: useDebounced(q, 250), archived })}`, { keep: true });
  const [edit, setEdit] = useState<Doc | "new" | null>(null), [open, setOpen] = useState<number | null>(null);
  const read = useSave<Doc>((d) => ({ path: `/library/${d.id}/read` }), { say: "Marked as read" });
  const all = list.data ?? [], folders = [...new Set(all.map((d) => d.folder))], rows = all.filter((d) => !folder || d.folder === folder), due = all.filter((d) => d.mustRead && !d.readIt && d.status === "ACTIVE");
  const get = (d: Doc) => saveFile(`${H}/library/${d.id}/file`, d.originalName).catch((e) => toast({ tone: "error", title: "Could not open it", body: errorMessage(e) }));
  return (
    <>
      <PageHeader title="Documents" description="Policies, procedures, forms and notices." actions={can("library.manage") && <Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add document</Button>} />
      {due.length > 0 && <div className="mb-4"><Alert tone="warning" title={`${due.length} to read`}>{due.map((d) => d.title).join(", ")}. Open each one, then mark it as read.</Alert></div>}
      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2"><SearchBox value={q} onChange={setQ} placeholder="Title or folder" /><select className="input w-auto py-2 text-sm" aria-label="Folder" value={folder} onChange={(e) => setFolder(e.target.value)}><option value="">Every folder</option>{folders.map((f) => <option key={f}>{f}</option>)}</select>{can("library.manage") && <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={archived} onChange={(e) => setArchived(e.target.checked)} />Put away</label>}</div>
        {list.isLoading ? <Spinner /> : list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : !rows.length ? <Empty title="No documents" /> : (
          <ul className="divide-y divide-line">
            {rows.map((d) => (
              <li key={d.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3 first:pt-0">
                <span className="min-w-56 flex-1"><button className="text-left font-semibold text-navy hover:underline" onClick={() => setOpen(d.id)}>{d.title}</button>{d.mustRead && <span className="ml-2"><Badge tone={d.readIt ? "green" : "gold"}>{d.readIt ? "You have read it" : "Must be read"}</Badge></span>}<span className="block text-xs text-slate">{[d.folder, `version ${d.versionNo}`, date(d.versionAt), d.audience === "DEPARTMENT" ? `${d.departmentName} only` : d.audience === "MANAGERS" ? "managers only" : null, d.readers !== null && `${d.readers} have read it`].filter(Boolean).join(" · ")}</span></span>
                <Button size="sm" variant="secondary" onClick={() => get(d)}><Download className="size-4" aria-hidden />Open</Button>
                {d.mustRead && !d.readIt && <Button size="sm" onClick={() => read.mutate(d)}>I have read it</Button>}
              </li>
            ))}
          </ul>
        )}
      </Card>
      {edit && <DocForm doc={edit === "new" ? undefined : edit} onClose={() => setEdit(null)} />}
      {open && <View id={open} onClose={() => setOpen(null)} onEdit={(d) => { setOpen(null); setEdit(d); }} />}
    </>
  );
}

function FileBox({ set }: { set: (f: File | null) => void }) {
  return <label className="block"><span className="label">File</span><input type="file" className="input" accept=".pdf,.png,.jpg,.jpeg,.webp,.docx,.xlsx" onChange={(e) => set(e.target.files?.[0] ?? null)} /><span className="mt-1 block text-xs text-slate">PDF, Word, Excel or a picture, up to 4 MB.</span></label>;
}

function DocForm({ doc, onClose }: { doc?: Doc; onClose: () => void }) {
  const departments = useDepartments();
  const qc = useQueryClient(), toast = useToast();
  const fields: F[] = [{ name: "title", label: "Title", required: true }, { name: "folder", label: "Folder", required: true, placeholder: "Policies" }, { name: "audience", label: "Who can see it", type: "select", required: true, options: [["EVERYBODY", "Everybody"], ["DEPARTMENT", "One department"], ["MANAGERS", "Managers"]] }, { name: "departmentId", label: "Department", type: "select", required: true, options: departmentOptions(departments.data), show: (v) => v.audience === "DEPARTMENT" }, { name: "reviewOn", label: "Look at it again on", type: "date" }, { name: "mustRead", label: "Everybody it is for must read it", type: "check" }, { name: "description", label: "About it", type: "textarea", wide: true }];
  const [v, setV] = useState(() => valuesFrom(fields, doc, { audience: "EVERYBODY" })), [file, setFile] = useState<File | null>(null), [busy, setBusy] = useState(false), [error, setError] = useState<string | null>(null);
  const save = async () => {
    setError(null);
    if (!doc && !file) return setError("Choose the file.");
    if (file && file.size > LIMIT) return setError("Choose a file of up to 4 MB.");
    setBusy(true);
    try {
      const details = { mustRead: false, ...bodyFrom(fields, v) };
      if (doc) await api("PUT", `${H}/library/${doc.id}`, { body: details });
      else {
        const form = new FormData();
        form.append("details", new Blob([JSON.stringify(details)], { type: "application/json" }));
        form.append("file", file!);
        await api("POST", `${H}/library`, { body: form });
      }
      qc.invalidateQueries({ queryKey: ["hospital"] });
      toast({ tone: "success", title: doc ? "Saved" : "Document added" });
      onClose();
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog open onClose={onClose} size="lg" title={doc ? `Edit ${doc.title}` : "Add a document"} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button form="doc-form" type="submit" loading={busy}>Save</Button></>}>
      <form id="doc-form" className="flex flex-col gap-4" onSubmit={(e) => { e.preventDefault(); void save(); }}><Fields fields={fields} values={v} set={setV} />{!doc && <FileBox set={setFile} />}{error && <Alert tone="error">{error}</Alert>}</form>
    </Dialog>
  );
}

function View({ id, onClose, onEdit }: { id: number; onClose: () => void; onEdit: (d: Doc) => void }) {
  const can = useCan(), qc = useQueryClient(), toast = useToast();
  const q = useH<Doc>(`/library/${id}`), d = q.data;
  const [file, setFile] = useState<File | null>(null), [note, setNote] = useState(""), [adding, setAdding] = useState(false), [busy, setBusy] = useState(false);
  const away = useSave<boolean>((back) => ({ path: `/library/${id}/archive`, body: { back } }), { say: (_, back) => (back ? "Back in the library" : "Put away"), then: onClose });
  const send = async () => {
    if (!file) return;
    if (file.size > LIMIT) return toast({ tone: "error", title: "Choose a file of up to 4 MB" });
    setBusy(true);
    try {
      const form = new FormData();
      form.append("file", file);
      await api("POST", `${H}/library/${id}/version${query({ note })}`, { body: form });
      qc.invalidateQueries({ queryKey: ["hospital"] });
      toast({ tone: "success", title: "New version added" });
      setAdding(false);
    } catch (e) {
      toast({ tone: "error", title: "Not added", body: errorMessage(e) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog open onClose={onClose} size="lg" title={d?.title ?? "Document"} footer={d && can("library.manage") && <><Button variant="secondary" loading={away.isPending} onClick={() => away.mutate(d.status !== "ACTIVE")}>{d.status === "ACTIVE" ? "Put away" : "Bring back"}</Button><Button variant="secondary" onClick={() => onEdit(d)}>Edit</Button><Button onClick={() => setAdding(true)}>New version</Button></>}>
      {!d ? q.isLoading ? <Spinner /> : <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          {d.description && <p className="text-sm">{d.description}</p>}
          {adding && <div className="flex flex-col gap-3 rounded-xl bg-cloud p-4"><FileBox set={setFile} /><input className="input" aria-label="What changed" placeholder="What changed (optional)" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} /><Button className="self-start" disabled={!file} loading={busy} onClick={send}>Add version</Button></div>}
          <List rows={d.versions} keyOf={(v) => v.versionNo} empty="No versions" cols={[{ head: "Version", main: true, cell: (v) => `Version ${v.versionNo}` }, { head: "What changed", cell: (v) => v.note ?? "—" }, { head: "Added", cell: (v) => `${dateTime(v.createdAt)}, ${v.byName}` }]} actions={(v) => <Button size="sm" variant="ghost" onClick={() => saveFile(`${H}/library/${id}/file?version=${v.versionNo}`, v.originalName)}>Open</Button>} />
          {d.people && d.mustRead && <div><h3 className="mb-2 text-sm font-bold">Who has read it</h3><List rows={d.people} empty="Nobody has an account yet" cols={[{ head: "Name", main: true, cell: (p) => p.fullName }, { head: "Department", cell: (p) => p.departmentName ?? "—" }, { head: "Read", cell: (p) => (p.readAt ? dateTime(p.readAt) : <Badge tone="gold">Not yet</Badge>) }]} /></div>}
        </div>
      )}
    </Dialog>
  );
}
