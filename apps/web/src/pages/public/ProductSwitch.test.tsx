import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes, useLocation } from "react-router-dom";
import { expect, it } from "vitest";
import { ProductSwitch } from "./ProductSwitch";

function Where() {
  const l = useLocation();
  return <p>{l.pathname} {(l.state as { email?: string } | null)?.email}</p>;
}

it("switches sign-in to the other product and keeps the typed email", async () => {
  render(<MemoryRouter initialEntries={["/app/login"]}><Routes>
    <Route path="/app/login" element={<ProductSwitch current="BUSINESS" email="ada@example.com" />} />
    <Route path="*" element={<Where />} />
  </Routes></MemoryRouter>);
  await userEvent.click(screen.getByRole("button", { name: "Business OS. Switch product" }));
  expect(screen.getByRole("button", { name: /business os.*you are here/i })).toHaveAttribute("aria-current", "true");
  await userEvent.click(screen.getByRole("button", { name: /hospital os/i }));
  expect(await screen.findByText("/hospital/login ada@example.com")).toBeInTheDocument();
});
