import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { Logo } from "../../brand/Logo";
import { HospitalMark } from "../hospital/HospitalMark";

export function AuthShell({ title, subtitle, children, wide, product }: { product?: "BUSINESS" | "HOSPITAL"; title: string; subtitle?: ReactNode; children: ReactNode; wide?: boolean }) {
  return (
    <div className={`flex min-h-screen flex-col items-center justify-center px-4 py-10 ${product === "HOSPITAL" ? "theme-hospital bg-navy text-charcoal" : "bg-[radial-gradient(ellipse_at_top,_#1f2c47,_#101c32_60%)]"}`}>
      {product === "HOSPITAL"
        ? <Link to="/hospital" className="flex items-center gap-3 font-display text-xl font-extrabold text-white"><HospitalMark className="size-10" />Hospital OS</Link>
        : <Link to="/" aria-label="InventryPro home"><Logo dark tagline /></Link>}
      <div className={`card mt-8 w-full p-6 sm:p-8 ${wide ? "max-w-2xl" : "max-w-md"}`}>
        <h1 className="text-2xl font-extrabold">{title}</h1>
        {subtitle && <p className="mt-1.5 text-slate">{subtitle}</p>}
        <div className="mt-6">{children}</div>
      </div>
    </div>
  );
}
