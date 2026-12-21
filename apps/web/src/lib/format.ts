const naira = new Intl.NumberFormat("en-NG", { style: "currency", currency: "NGN", minimumFractionDigits: 2 });
const dateFmt = new Intl.DateTimeFormat("en-NG", { day: "numeric", month: "short", year: "numeric" });
const dateTimeFmt = new Intl.DateTimeFormat("en-NG", { day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit" });

/** Amounts arrive from the API as decimal strings or numbers; they are only formatted here, never calculated. */
export function money(v: unknown, currency = "NGN") {
  if (v === null || v === undefined || v === "") return "—";
  const n = Number(v);
  if (currency !== "NGN") return `${currency} ${n.toLocaleString("en-NG", { minimumFractionDigits: 2 })}`;
  return naira.format(n);
}

export function date(v: unknown) {
  return v ? dateFmt.format(new Date(String(v))) : "—";
}

export function dateTime(v: unknown) {
  return v ? dateTimeFmt.format(new Date(String(v))) : "—";
}

export function titleCase(v: string | null | undefined) {
  return (v ?? "").toLowerCase().replace(/_/g, " ").replace(/\b\w/g, (c) => c.toUpperCase());
}

export function newKey() {
  return crypto.randomUUID();
}
