import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { setToken } from "../../lib/api";
import { renderWithProviders, stubFetch } from "../../test/render";
import { PaystackPanel, type PaystackView } from "./PaystackPanel";

const saved: PaystackView = {
  enabled: true,
  mode: "TEST",
  active: true,
  usingEnvironmentKey: false,
  test: { publicKey: "pk_test_abc123", secretKeyHint: "sk_test_••••••••9f3a", hasSecretKey: true },
  live: { publicKey: "", secretKeyHint: "", hasSecretKey: false },
  lastCheck: { at: "2026-12-11T10:00:00Z", mode: "TEST", ok: true, message: "Paystack accepted the key." },
  webhookUrl: "http://localhost:8080/api/webhooks/payments/paystack",
  callbackUrl: "http://localhost:5173/app/billing/return",
};

describe("Paystack settings panel", () => {
  it("never shows a saved secret key and keeps it when the field is left empty", async () => {
    setToken("admin", "t");
    const calls = stubFetch({
      "GET /api/platform/settings/payments/paystack": () => ({ body: saved }),
      "PUT /api/platform/settings/payments/paystack": () => ({ body: saved }),
    });
    renderWithProviders(<PaystackPanel />);
    const secret = await screen.findAllByLabelText("Secret key");
    expect(secret[0]).toHaveValue("");
    expect(secret[0]).toHaveAttribute("type", "password");
    expect(secret[0]).toHaveAttribute("placeholder", "Saved: sk_test_••••••••9f3a");
    expect(screen.getByText(saved.webhookUrl)).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: /save payment settings/i }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const put = calls.find((c) => c.method === "PUT")!.body as Record<string, unknown>;
    expect(put.testSecretKey).toBe("");
    expect(put.enabled).toBe(true);
    expect(put.mode).toBe("TEST");
    expect(await screen.findByText(/paystack is on in test mode/i)).toBeInTheDocument();
  });

  it("reports a key Paystack rejected and says nothing was saved", async () => {
    setToken("admin", "t");
    stubFetch({
      "GET /api/platform/settings/payments/paystack": () => ({ body: { ...saved, enabled: false, active: false, test: { publicKey: "", secretKeyHint: "", hasSecretKey: false } } }),
      "PUT /api/platform/settings/payments/paystack": () => ({ status: 400, body: { code: "KEY_REJECTED", message: "Paystack rejected this key. Nothing was saved." } }),
    });
    renderWithProviders(<PaystackPanel />);
    const [testSecret] = await screen.findAllByLabelText("Secret key");
    await userEvent.type(testSecret, "sk_test_wrong");
    await userEvent.click(screen.getByRole("switch"));
    await userEvent.click(screen.getByRole("button", { name: /save payment settings/i }));
    expect(await screen.findByText(/nothing was saved/i)).toBeInTheDocument();
  });
});
