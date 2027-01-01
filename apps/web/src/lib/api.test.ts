import { describe, expect, it, vi } from "vitest";
import { ApiError, api, setToken } from "./api";
import { stubFetch } from "../test/render";

describe("api client", () => {
  it("refreshes an expired access token once and repeats the request", async () => {
    setToken("user", "expired");
    let first = true;
    const calls = stubFetch({
      "GET /api/billing": () => {
        if (first) {
          first = false;
          return { status: 401, body: { code: "TOKEN_EXPIRED", message: "Expired" } };
        }
        return { body: { ok: true } };
      },
      "POST /api/auth/refresh": () => ({ body: { accessToken: "fresh", expiresIn: 900 } }),
    });
    await expect(api("GET", "/api/billing")).resolves.toEqual({ ok: true });
    expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual(["GET /api/billing", "POST /api/auth/refresh", "GET /api/billing"]);
    expect(calls[2].headers.Authorization).toBe("Bearer fresh");
    // Cookie endpoints require this header, which a cross-site form cannot send.
    expect(calls[1].headers["X-Requested-With"]).toBe("XMLHttpRequest");
  });

  it("waits when the service is busy instead of signing the person out", async () => {
    vi.useFakeTimers();
    setToken("user", "mine");
    let n = 0;
    const calls = stubFetch({ "GET /api/auth/me": () => (++n < 3 ? { status: 429, body: { code: "RATE_LIMITED", message: "Wait" } } : { body: { ok: true } }) });
    const answer = api("GET", "/api/auth/me");
    await vi.advanceTimersByTimeAsync(20_000);
    await expect(answer).resolves.toEqual({ ok: true });
    expect(calls).toHaveLength(3);
    vi.useRealTimers();
  });

  it("keeps business and administrator sessions apart", async () => {
    setToken("user", "user-token");
    setToken("admin", "admin-token");
    const calls = stubFetch({ "GET /api/platform/dashboard": () => ({ body: {} }) });
    await api("GET", "/api/platform/dashboard", { realm: "admin" });
    expect(calls[0].headers.Authorization).toBe("Bearer admin-token");
  });

  it("turns API errors into readable messages with field details", async () => {
    stubFetch({ "PUT /api/platform/plans/4": () => ({ status: 422, body: { code: "PLAN_IN_USE", message: "Businesses are on this plan.", fields: {} } }) });
    const e = (await api("PUT", "/api/platform/plans/4", { realm: "admin", body: {} }).catch((x) => x)) as ApiError;
    expect(e).toBeInstanceOf(ApiError);
    expect(e.code).toBe("PLAN_IN_USE");
    expect(e.message).toBe("Businesses are on this plan.");
  });
});
