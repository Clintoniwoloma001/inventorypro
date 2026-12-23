/// <reference types="vitest/config" />
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";
import { VitePWA } from "vite-plugin-pwa";

// In development the Vite server forwards /api to the Spring Boot API, so the browser sees one origin and the
// refresh-token cookie stays first-party.
declare const process: { env: Record<string, string | undefined> };
const apiTarget = process.env.VITE_API_PROXY ?? "http://localhost:8080";

/**
 * Writes hospital.html, the same page as index.html but announcing the Hospital OS app. The server sends it for /hospital, so
 * the browser (and an iPhone's Add to Home Screen) sees the right app from the first byte.
 */
function hospitalPage(): Plugin {
  return {
    name: "hospital-page",
    apply: "build",
    enforce: "post",
    generateBundle: {
      order: "post",
      handler(_, bundle) {
        const page = bundle["index.html"];
        if (page?.type !== "asset" || typeof page.source !== "string") throw new Error("hospital.html: index.html is not in the build");
        let html = page.source;
        for (const [from, to] of [
          ['href="/manifest.webmanifest"', 'href="/hospital.webmanifest"'],
          ['href="/icons/apple-touch-icon.png"', 'href="/icons/hospital-touch.png"'],
          ['name="apple-mobile-web-app-title" content="InventryPro"', 'name="apple-mobile-web-app-title" content="Hospital OS"'],
          ['name="theme-color" content="#101C32"', 'name="theme-color" content="#0b2545"'],
          ["<title>InventryPro — Smarter Business. Greater Profit.</title>", "<title>Hospital OS by InventryPro</title>"],
          ['content="Business Management, Inventory, Sales and Accounting."', 'content="Staff, attendance, stores, dispensing and approvals for hospitals."'],
        ]) {
          if (!html.includes(from)) throw new Error(`hospital.html: ${from} is not in index.html`);
          html = html.replace(from, to);
        }
        this.emitFile({ type: "asset", fileName: "hospital.html", source: html });
      },
    },
  };
}

export default defineConfig({
  plugins: [
    react(),
    tailwindcss(),
    VitePWA({
      strategies: "injectManifest",
      srcDir: "src",
      filename: "sw.ts",
      registerType: "prompt",
      injectRegister: false,
      includeManifestIcons: false, // already matched by globPatterns below
      injectManifest: {
        // Versioned build output only. config.js is runtime configuration and must always come from the server.
        globPatterns: ["**/*.{js,css,woff2,svg,png}", "offline.html"],
        globIgnores: ["config.js"],
      },
      manifest: {
        name: "InventryPro",
        short_name: "InventryPro",
        description: "Business Management, Inventory, Sales and Accounting.",
        // Only its own pages: an app that claims the whole site stops the browser offering Hospital OS beside it.
        id: "/app",
        start_url: "/app",
        scope: "/app",
        display: "standalone",
        orientation: "any",
        background_color: "#F4F7FA",
        theme_color: "#101C32",
        categories: ["business", "finance", "productivity"],
        icons: [
          { src: "/icons/icon-192.png", sizes: "192x192", type: "image/png", purpose: "any" },
          { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any" },
          { src: "/icons/maskable-192.png", sizes: "192x192", type: "image/png", purpose: "maskable" },
          { src: "/icons/maskable-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
        ],
      },
      devOptions: { enabled: false },
    }),
    hospitalPage(),
  ],
  server: {
    port: 5173,
    strictPort: true,
    proxy: { "/api": { target: apiTarget, changeOrigin: false } },
  },
  preview: { port: 5173, proxy: { "/api": { target: apiTarget } } },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["src/test/setup.ts"],
    css: false,
  },
});
