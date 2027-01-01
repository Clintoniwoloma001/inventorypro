import { render } from "@testing-library/react";
import { beforeEach, expect, it } from "vitest";
import { bedLabels } from "../pages/hospital/clinical/shared";
import { useTab } from "./branding";

const Tab = ({ icon }: { icon: string | null }) => { useTab("Serene Hospital", icon); return null; };
const icons = () => [...document.querySelectorAll('link[rel~="icon"]')].map((l) => l.getAttribute("href"));

beforeEach(() => { document.head.innerHTML = '<link rel="icon" href="/favicon.svg" type="image/svg+xml"><link rel="icon" href="/icons/favicon-32.png" sizes="32x32"><link rel="apple-touch-icon" href="/touch.png">'; });

it("leaves only the organisation's icon while its workspace is open, and ours again afterwards", () => {
  const { unmount, rerender } = render(<Tab icon={null} />);
  expect(icons()).toEqual(["/favicon.svg", "/icons/favicon-32.png"]);
  rerender(<Tab icon="data:image/png;base64,AA" />);
  expect(icons()).toEqual(["data:image/png;base64,AA"]);
  rerender(<Tab icon="data:image/png;base64,BB" />);
  expect(icons()).toEqual(["data:image/png;base64,BB"]);
  unmount();
  expect(icons()).toEqual(["/favicon.svg", "/icons/favicon-32.png"]);
  expect(document.querySelector('link[rel="apple-touch-icon"]')).not.toBeNull();
});

it("names a ward's beds from a number, and never drops one with a patient in it", () => {
  expect(bedLabels("", 3)).toEqual(["Bed 1", "Bed 2", "Bed 3"]);
  expect(bedLabels("A1, A2, A2", null)).toEqual(["A1", "A2"]);
  expect(bedLabels("Bed 1, Window", 3)).toEqual(["Bed 1", "Window", "Bed 2"]);
  expect(bedLabels("Bed 1, Bed 2, Bed 3", 1, ["Bed 3"])).toEqual(["Bed 3"]);
  expect(bedLabels("A1", 0)).toEqual([]);
});
