import clsx from "clsx";
import { Loader2, X, AlertTriangle, CheckCircle2, Info } from "lucide-react";
import { forwardRef, useEffect, useId, useRef, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode, type SelectHTMLAttributes } from "react";

type Variant = "primary" | "secondary" | "ghost" | "danger" | "navy";

export const Button = forwardRef<HTMLButtonElement, ButtonHTMLAttributes<HTMLButtonElement> & { variant?: Variant; loading?: boolean; size?: "sm" | "md" | "lg" }>(
  function Button({ variant = "primary", loading, size = "md", className, children, disabled, ...rest }, ref) {
    return (
      <button
        ref={ref}
        disabled={disabled || loading}
        className={clsx(
          "inline-flex items-center justify-center gap-2 rounded-xl font-semibold transition active:scale-[.98] disabled:cursor-not-allowed disabled:opacity-60",
          size === "sm" && "px-3 py-1.5 text-sm",
          size === "md" && "px-4 py-2.5 text-[15px]",
          size === "lg" && "px-6 py-3.5 text-base",
          variant === "primary" && "bg-emerald text-white shadow-sm shadow-emerald/30 hover:bg-emerald-600",
          variant === "navy" && "bg-navy text-white hover:bg-navy-700",
          variant === "secondary" && "border border-line bg-white text-navy hover:border-slate/40 hover:bg-cloud",
          variant === "ghost" && "text-navy hover:bg-navy/5",
          variant === "danger" && "bg-danger text-white hover:bg-danger/90",
          className,
        )}
        {...rest}
      >
        {loading && <Loader2 className="size-4 animate-spin" aria-hidden />}
        {children}
      </button>
    );
  },
);

export function Field({ label, error, hint, children, htmlFor }: { label: string; error?: string; hint?: ReactNode; children: ReactNode; htmlFor?: string }) {
  return (
    <div>
      <label className="label" htmlFor={htmlFor}>
        {label}
      </label>
      {children}
      {error ? <p className="mt-1.5 text-sm text-danger">{error}</p> : hint ? <p className="mt-1.5 text-sm text-slate">{hint}</p> : null}
    </div>
  );
}

export const Input = forwardRef<HTMLInputElement, InputHTMLAttributes<HTMLInputElement> & { label: string; error?: string; hint?: ReactNode }>(
  function Input({ label, error, hint, className, id, ...rest }, ref) {
    const auto = useId();
    const fid = id ?? auto;
    return (
      <Field label={label} error={error} hint={hint} htmlFor={fid}>
        <input ref={ref} id={fid} aria-invalid={!!error} className={clsx("input", error && "input-error", className)} {...rest} />
      </Field>
    );
  },
);

export const Select = forwardRef<HTMLSelectElement, SelectHTMLAttributes<HTMLSelectElement> & { label: string; error?: string; hint?: ReactNode }>(
  function Select({ label, error, hint, className, id, children, ...rest }, ref) {
    const auto = useId();
    const fid = id ?? auto;
    return (
      <Field label={label} error={error} hint={hint} htmlFor={fid}>
        <select ref={ref} id={fid} aria-invalid={!!error} className={clsx("input pr-8", error && "input-error", className)} {...rest}>
          {children}
        </select>
      </Field>
    );
  },
);

export function Toggle({ checked, onChange, label, description, disabled }: { checked: boolean; onChange: (v: boolean) => void; label: string; description?: ReactNode; disabled?: boolean }) {
  const id = useId();
  return (
    <div className="flex items-start justify-between gap-4">
      <div>
        <label htmlFor={id} className="font-medium text-navy">
          {label}
        </label>
        {description && <p className="mt-0.5 text-sm text-slate">{description}</p>}
      </div>
      <button
        id={id}
        type="button"
        role="switch"
        aria-checked={checked}
        disabled={disabled}
        onClick={() => onChange(!checked)}
        className={clsx("relative h-7 w-12 shrink-0 rounded-full transition disabled:opacity-50", checked ? "bg-emerald" : "bg-slate/30")}
      >
        <span className={clsx("absolute top-1 size-5 rounded-full bg-white shadow transition-all", checked ? "left-6" : "left-1")} />
      </button>
    </div>
  );
}

export function Card({ title, description, actions, children, className }: { title?: ReactNode; description?: ReactNode; actions?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={clsx("card min-w-0 p-5 sm:p-6", className)}>
      {(title || actions) && (
        <div className="mb-5 flex flex-wrap items-start justify-between gap-3">
          <div className="mr-auto">
            {title && <h2 className="text-lg font-bold">{title}</h2>}
            {description && <p className="mt-1 text-sm text-slate">{description}</p>}
          </div>
          {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
        </div>
      )}
      {children}
    </section>
  );
}

const tones = {
  green: "bg-emerald-50 text-emerald-600 ring-emerald/20",
  gold: "bg-gold-50 text-[#9a6b00] ring-gold/30",
  red: "bg-danger-50 text-danger ring-danger/20",
  navy: "bg-navy/5 text-navy ring-navy/10",
  slate: "bg-cloud text-slate ring-slate/20",
};

export function Badge({ tone = "slate", children }: { tone?: keyof typeof tones; children: ReactNode }) {
  return <span className={clsx("inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-xs font-semibold ring-1 ring-inset", tones[tone])}>{children}</span>;
}

export function statusTone(status?: string | null): keyof typeof tones {
  switch (status) {
    case "ACTIVE":
    case "SUCCESS":
    case "PAID":
    case "PROCESSED":
    case "COMPLETED":
    case "RECEIVED":
    case "CLOSED":
    case "POSTED":
    case "OK":
      return "green";
    case "TRIALING":
    case "PAST_DUE":
    case "PENDING_PAYMENT":
    case "INITIATED":
    case "OPEN":
    case "PART_PAID":
    case "PARTIALLY_RECEIVED":
    case "DRAFT":
    case "LOW":
    case "UNPAID":
      return "gold";
    case "SUSPENDED":
    case "EXPIRED":
    case "FAILED":
    case "MISMATCH":
    case "CANCELLED":
    case "DISABLED":
    case "OVERDUE":
    case "OUT":
    case "REVERSED":
      return "red";
    case "APPROVED":
      return "navy";
    case "LIFETIME":
      return "navy";
    default:
      return "slate";
  }
}

export function Alert({ tone = "info", title, children }: { tone?: "info" | "success" | "warning" | "error"; title?: ReactNode; children?: ReactNode }) {
  const Icon = tone === "success" ? CheckCircle2 : tone === "info" ? Info : AlertTriangle;
  return (
    <div
      role={tone === "error" ? "alert" : "status"}
      className={clsx(
        "flex gap-3 rounded-xl border p-3.5 text-sm",
        tone === "info" && "border-navy/10 bg-navy/[.03] text-navy",
        tone === "success" && "border-emerald/30 bg-emerald-50 text-emerald-600",
        tone === "warning" && "border-gold/40 bg-gold-50 text-[#8a5f00]",
        tone === "error" && "border-danger/30 bg-danger-50 text-danger",
      )}
    >
      <Icon className="mt-0.5 size-4 shrink-0" aria-hidden />
      <div>
        {title && <p className="font-semibold">{title}</p>}
        {children && <div className={clsx(title && "mt-0.5", "leading-relaxed")}>{children}</div>}
      </div>
    </div>
  );
}

export function Spinner({ label = "Loading" }: { label?: string }) {
  return (
    <div className="flex items-center justify-center gap-2 py-16 text-slate" role="status">
      <Loader2 className="size-5 animate-spin" aria-hidden />
      <span>{label}…</span>
    </div>
  );
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="rounded-xl border border-dashed border-line px-6 py-12 text-center">
      <p className="font-semibold text-navy">{title}</p>
      {children && <div className="mt-1 text-sm text-slate">{children}</div>}
    </div>
  );
}

export function Dialog({ open, onClose, title, children, footer, wide, size }: { open: boolean; onClose: () => void; title: string; children: ReactNode; footer?: ReactNode; wide?: boolean; size?: "md" | "lg" | "xl" }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    if (open && !d.open) d.showModal?.();
    if (!open && d.open) d.close?.();
  }, [open]);
  if (!open) return null;
  return (
    <dialog
      ref={ref}
      open={typeof HTMLDialogElement === "undefined" || !HTMLDialogElement.prototype.showModal ? true : undefined}
      onClose={onClose}
      onCancel={onClose}
      aria-label={title}
      className={clsx("m-auto max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] overflow-y-auto rounded-2xl border-0 bg-white p-0 text-charcoal shadow-2xl backdrop:bg-navy/50 backdrop:backdrop-blur-sm", size === "xl" ? "max-w-5xl" : size === "lg" || wide ? "max-w-2xl" : "max-w-md")}
    >
      <div className="sticky top-0 z-10 flex items-center justify-between border-b border-line bg-white px-5 py-4">
        <h2 className="text-lg font-bold">{title}</h2>
        <button type="button" onClick={onClose} className="rounded-lg p-1.5 text-slate hover:bg-cloud" aria-label="Close">
          <X className="size-5" />
        </button>
      </div>
      <div className="px-5 py-5">{children}</div>
      {footer && <div className="sticky bottom-0 flex flex-wrap justify-end gap-2 border-t border-line bg-white px-5 py-4">{footer}</div>}
    </dialog>
  );
}

export function PageHeader({ title, description, actions }: { title: string; description?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
      <div>
        <h1 className="text-2xl font-extrabold sm:text-[28px]">{title}</h1>
        {description && <p className="mt-1 max-w-2xl text-slate">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap items-end gap-2">{actions}</div>}
    </div>
  );
}

export function Stat({ label, value, hint, tone }: { label: string; value: ReactNode; hint?: ReactNode; tone?: "green" | "gold" | "red" }) {
  return (
    <div className="card p-5">
      <p className="text-sm font-medium text-slate">{label}</p>
      <p className={clsx("num mt-2 font-display text-2xl font-extrabold text-navy", tone === "green" && "text-emerald-600", tone === "red" && "text-danger")}>{value}</p>
      {hint && <p className="mt-1 text-xs text-slate">{hint}</p>}
    </div>
  );
}
