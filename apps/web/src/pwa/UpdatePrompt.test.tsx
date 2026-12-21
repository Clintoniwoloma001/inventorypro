import { act, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { useFinancialTransaction } from "./busy";
import { UpdatePrompt, announceUpdate } from "./UpdatePrompt";

function Payment({ busy }: { busy: boolean }) {
  useFinancialTransaction(busy);
  return null;
}

describe("update prompt", () => {
  it("waits until no payment or sale is in progress", () => {
    const apply = vi.fn();
    const { rerender } = render(<><Payment busy /><UpdatePrompt /></>);
    act(() => announceUpdate(apply));
    expect(screen.queryByText(/new version/i)).not.toBeInTheDocument();
    rerender(<><Payment busy={false} /><UpdatePrompt /></>);
    expect(screen.getByText(/new version/i)).toBeInTheDocument();
    act(() => screen.getByRole("button", { name: "Reload" }).click());
    expect(apply).toHaveBeenCalledOnce();
  });
});
