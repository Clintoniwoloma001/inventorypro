import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { OldFiles } from "./OldSystem";

afterEach(() => vi.unstubAllGlobals());

const pdf = (name: string) => new File(["%PDF-"], name, { type: "application/pdf" });

it("sends four files at a time, takes more while it works, and sends none twice", async () => {
  const waiting: (() => void)[] = [], sent: string[] = [];
  let most = 0;
  vi.stubGlobal("fetch", vi.fn((_: string, o: RequestInit) => {
    if (o.method !== "POST") return Promise.resolve(new Response('["f1"]', { status: 200, headers: { "Content-Type": "application/json" } }));
    sent.push(String((o.body as FormData).get("ref")));
    return new Promise<Response>((done) => { waiting.push(() => done(new Response('{"added":true}', { status: 200 }))); most = Math.max(most, waiting.length); });
  }));
  render(<QueryClientProvider client={new QueryClient()}><OldFiles sources={["Old"]} /></QueryClientProvider>);
  const input = screen.getByLabelText("Files for patients");
  fireEvent.change(input, { target: { files: [1, 2, 3, 4, 5, 6, 7].map((n) => pdf(`P-${n}__f${n}__2026-01-01__Scan.pdf`)) } });
  await waitFor(() => expect(waiting).toHaveLength(4));
  fireEvent.change(input, { target: { files: [pdf("P-7__f7__2026-01-01__Scan.pdf"), pdf("P-8__f8__2026-01-01__Scan.pdf"), pdf("nobody.pdf")] } });
  await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("of 10"));
  expect(window.dispatchEvent(new Event("beforeunload", { cancelable: true }))).toBe(false);
  while (sent.length < 7 || waiting.length) await act(async () => { waiting.splice(0).forEach((f) => f()); await new Promise((r) => setTimeout(r, 5)); });
  await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("10 of 10. 7 added, 2 already here, 1 not added."));
  expect(most).toBe(4);
  expect([...sent].sort()).toEqual(["f2", "f3", "f4", "f5", "f6", "f7", "f8"]);
  expect(screen.getByRole("status")).not.toHaveTextContent("Keep this page open");
});
