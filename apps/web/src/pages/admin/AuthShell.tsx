import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { Logo } from "../../brand/Logo";

export function AuthShell({ title, subtitle, children, wide }: { title: string; subtitle?: ReactNode; children: ReactNode; wide?: boolean }) {
  return (
    <div className="flex min-h-screen flex-col items-center justify-center bg-[radial-gradient(ellipse_at_top,_#1f2c47,_#101c32_60%)] px-4 py-10">
      <Link to="/" aria-label="InventryPro home"><Logo dark tagline /></Link>
      <div className={`card mt-8 w-full p-6 sm:p-8 ${wide ? "max-w-2xl" : "max-w-md"}`}>
        <h1 className="text-2xl font-extrabold">{title}</h1>
        {subtitle && <p className="mt-1.5 text-slate">{subtitle}</p>}
        <div className="mt-6">{children}</div>
      </div>
    </div>
  );
}
