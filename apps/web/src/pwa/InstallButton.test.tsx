import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router-dom";
import { InstallButton } from "./InstallButton";
import { __resetInstallState, type BeforeInstallPromptEvent } from "./install";

const realUA = navigator.userAgent;
function setUserAgent(ua: string) {
  Object.defineProperty(navigator, "userAgent", { value: ua, configurable: true });
}

afterEach(() => {
  setUserAgent(realUA);
  act(() => __resetInstallState());
});

describe("Install the App Here", () => {
  it("uses the browser's install prompt when one is available", async () => {
    const prompt = vi.fn(async () => {});
    const event = Object.assign(new Event("beforeinstallprompt"), { prompt, userChoice: Promise.resolve({ outcome: "accepted" as const }) }) as BeforeInstallPromptEvent;
    act(() => __resetInstallState(event));
    render(<InstallButton />, { wrapper: MemoryRouter });
    await userEvent.click(screen.getByRole("button", { name: /install the app here/i }));
    expect(prompt).toHaveBeenCalledOnce();
    // Accepted: the app is installed, so the button disappears.
    expect(screen.queryByRole("button", { name: /install the app here/i })).not.toBeInTheDocument();
  });

  it("explains Add to Home Screen on iPhone and iPad, which have no install prompt", async () => {
    setUserAgent("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 Mobile/15E148 Safari/604.1");
    act(() => __resetInstallState());
    render(<InstallButton />, { wrapper: MemoryRouter });
    await userEvent.click(screen.getByRole("button", { name: /install the app here/i }));
    expect(screen.getByText(/add to home screen/i)).toBeInTheDocument();
  });

  it("is hidden once InventryPro is installed", () => {
    act(() => __resetInstallState(null, true));
    render(<InstallButton />, { wrapper: MemoryRouter });
    expect(screen.queryByRole("button", { name: /install the app here/i })).not.toBeInTheDocument();
  });

  it("offers Hospital OS on hospital pages", async () => {
    render(<MemoryRouter initialEntries={["/hospital/login"]}><InstallButton /></MemoryRouter>);
    await userEvent.click(screen.getByRole("button", { name: "Install Hospital OS" }));
    expect(screen.getByRole("dialog", { name: "Install Hospital OS" })).toBeInTheDocument();
  });
});
