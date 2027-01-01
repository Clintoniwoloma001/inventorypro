import { useQuery } from "@tanstack/react-query";
import { useEffect, type CSSProperties } from "react";
import { apiFile, type Realm } from "./api";

export interface Branding {
  slug: string;
  displayName: string | null;
  logoFileId: number | null;
  faviconFileId: number | null;
  primaryColour: string | null;
  secondaryColour: string | null;
  accentColour: string | null;
  sidebarStyle: "DARK" | "LIGHT" | "BRAND";
  loginHeading: string | null;
  loginMessage: string | null;
  headerText: string | null;
  footerText: string | null;
  contactLine: string | null;
}

const channels = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
const luminance = (rgb: number[]) => {
  const [r, g, b] = rgb.map((v) => { const c = v / 255; return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
const toHex = (rgb: number[]) => `#${rgb.map((v) => Math.round(v).toString(16).padStart(2, "0")).join("")}`;

/** The nearest shade of a chosen colour that white text can still be read on. */
export function readable(hex: string, contrast = 4.5) {
  if (!/^#[0-9a-f]{6}$/i.test(hex)) return hex;
  let rgb = channels(hex);
  for (let i = 0; i < 40 && 1.05 / (luminance(rgb) + 0.05) < contrast; i++) rgb = rgb.map((v) => v * 0.94);
  return toHex(rgb);
}

const mix = (hex: string, w: number) => toHex(channels(hex).map((v) => v + (255 - v) * w));

/** An organisation's colours, given to every component through the theme's own variables. */
export function brandStyle(b: Partial<Branding> | null | undefined): CSSProperties {
  const out: Record<string, string> = {};
  if (b?.primaryColour) {
    const p = readable(b.primaryColour, 7);
    Object.assign(out, { "--color-navy": p, "--color-navy-800": mix(p, 0.05), "--color-navy-700": mix(p, 0.12), "--color-navy-600": mix(p, 0.2) });
  }
  if (b?.accentColour) {
    const a = readable(b.accentColour);
    Object.assign(out, { "--color-emerald": a, "--color-emerald-600": readable(b.accentColour, 5.5), "--color-emerald-50": mix(a, 0.9) });
  }
  if (b?.secondaryColour) out["--brand-secondary"] = b.secondaryColour;
  return out as CSSProperties;
}

/** An image behind sign-in, as an address an <img> can use. */
export function usePrivateImage(path: string | null, realm: Realm = "user") {
  const q = useQuery({ queryKey: ["image", realm, path], enabled: !!path, staleTime: 600_000, queryFn: async () => {
    const { blob } = await apiFile("GET", path!, { realm });
    return await new Promise<string>((ok, no) => {
      const r = new FileReader();
      r.onload = () => ok(r.result as string);
      r.onerror = () => no(r.error ?? new Error("The image could not be read"));
      r.readAsDataURL(blob);
    });
  } });
  return q.data ?? null;
}

/** The browser tab shows the organisation's own icon and name while it is on screen. */
export function useTab(title: string, icon: string | null) {
  useEffect(() => {
    const old = document.title;
    document.title = title;
    return () => { document.title = old; };
  }, [title]);
  useEffect(() => {
    if (!icon) return;
    // Every icon the page came with steps aside: a browser picks whichever of them it likes best, not the first.
    const ours = [...document.querySelectorAll<HTMLLinkElement>('link[rel~="icon"]')];
    const link = document.createElement("link");
    link.rel = "icon";
    link.href = icon;
    ours.forEach((l) => l.remove());
    document.head.append(link);
    return () => { link.remove(); document.head.append(...ours); };
  }, [icon]);
}
