import { useEffect } from "react";
import { useLocation } from "react-router-dom";
import { forgetInstallOffer } from "./install";

const APPS = {
  BUSINESS: { name: "InventryPro", manifest: "/manifest.webmanifest", touch: "/icons/apple-touch-icon.png", colour: "#101C32" },
  HOSPITAL: { name: "Hospital OS", manifest: "/hospital.webmanifest", touch: "/icons/hospital-touch.png", colour: "#0b2545" },
};

export const appAt = (path: string) => (/^\/hospital(\/|$)/.test(path) ? APPS.HOSPITAL : APPS.BUSINESS);

/**
 * Keeps the page's app (manifest, home-screen icon and name) in step with the address. A page opened directly already comes
 * from the server with the right one (see hospitalPage in vite.config.ts); this covers moving between products without a reload.
 */
export function useAppIdentity() {
  const app = appAt(useLocation().pathname);
  useEffect(() => {
    const set = (selector: string, attribute: string, value: string) => document.querySelector(selector)?.setAttribute(attribute, value);
    set('link[rel="apple-touch-icon"]', "href", app.touch);
    set('meta[name="apple-mobile-web-app-title"]', "content", app.name);
    set('meta[name="theme-color"]', "content", app.colour);
    const link = document.querySelector('link[rel="manifest"]');
    if (!link || link.getAttribute("href") === app.manifest) return;
    link.setAttribute("href", app.manifest);
    forgetInstallOffer();
  }, [app]);
}
