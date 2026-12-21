import { apiUrlFromConfig, toNotification, VIBRATION, type PushMessage } from "./pushMessage";

const msg = (over: Partial<PushMessage>): PushMessage => ({
  id: 42, title: "3 product(s) out of stock", body: "Solar Cable 6mm.", link: "/app/stock?filter=out", severity: "CRITICAL",
  event: "OUT_OF_STOCK", ring: 1, rings: 6, unread: 4, ack: "tok.sig", sentAt: "2026-12-12T03:00:00Z", ...over,
});

describe("toNotification", () => {
  it("makes critical alerts insistent: stays on screen, rings again, long vibration, acknowledge button", () => {
    const { title, options } = toNotification(msg({}));
    expect(title).toBe("🚨 3 product(s) out of stock");
    expect(options.requireInteraction).toBe(true);
    expect(options.renotify).toBe(true);
    expect(options.silent).toBe(false);
    expect(options.tag).toBe("n-42");
    expect(options.vibrate).toEqual(VIBRATION.CRITICAL);
    expect(options.actions?.map((a) => a.action)).toEqual(["ack", "open"]);
    expect(options.data).toEqual({ id: 42, link: "/app/stock?filter=out", ack: "tok.sig", severity: "CRITICAL" });
  });

  it("labels reminders and keeps the same tag so they replace the earlier ring", () => {
    const { title, options } = toNotification(msg({ ring: 3 }));
    expect(title).toBe("🚨 3 product(s) out of stock · reminder 2 of 5");
    expect(options.tag).toBe("n-42");
  });

  it("rings ordinary notifications once without holding the screen", () => {
    const { title, options } = toNotification(msg({ severity: "SUCCESS", title: "Payment received", rings: 1, link: null }));
    expect(title).toBe("Payment received");
    expect(options.requireInteraction).toBe(false);
    expect(options.vibrate).toEqual(VIBRATION.DEFAULT);
    expect(options.actions?.map((a) => a.action)).toEqual(["open"]);
    expect((options.data as { link: string }).link).toBe("/app/notifications");
  });

  it("uses a warning style for warnings", () => {
    const { title, options } = toNotification(msg({ severity: "WARNING", title: "Low stock" }));
    expect(title).toBe("⚠️ Low stock");
    expect(options.vibrate).toEqual(VIBRATION.WARNING);
    expect(options.requireInteraction).toBe(true);
  });
});

describe("apiUrlFromConfig", () => {
  it("reads the runtime API origin, or same origin when empty", () => {
    expect(apiUrlFromConfig('window.__INVENTRYPRO_CONFIG__ = { apiUrl: "https://api.example.com/" };')).toBe("https://api.example.com");
    expect(apiUrlFromConfig('window.__INVENTRYPRO_CONFIG__ = { apiUrl: "" };')).toBe("");
    expect(apiUrlFromConfig("garbage")).toBe("");
  });
});
