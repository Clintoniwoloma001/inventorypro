import clsx from "clsx";
import { Download, Share, SquarePlus, Plus } from "lucide-react";
import { useState } from "react";
import { Button, Dialog } from "../components/ui";
import { useLocation } from "react-router-dom";
import { appAt } from "./identity";
import { promptInstall, useInstallMode } from "./install";

/** Installs the app this page belongs to: InventryPro, or Hospital OS under /hospital. Hidden inside an installed app. */
export function InstallButton({ className, variant = "secondary", block }: { className?: string; variant?: "secondary" | "primary" | "navy" | "ghost"; block?: boolean }) {
  const { name } = appAt(useLocation().pathname);
  const mode = useInstallMode();
  const [dialog, setDialog] = useState<"ios" | "unsupported" | null>(null);
  if (mode === "installed") return null;

  const onClick = async () => {
    if (mode === "prompt") await promptInstall();
    else setDialog(mode);
  };

  return (
    <>
      <Button type="button" variant={variant} onClick={onClick} className={clsx(block && "w-full", className)}>
        <Download className="size-4" aria-hidden />
        {name === "Hospital OS" ? "Install Hospital OS" : "Install the App Here"}
      </Button>
      <Dialog open={dialog === "ios"} onClose={() => setDialog(null)} title={`Install ${name} on your iPhone or iPad`}>
        <ol className="space-y-4">
          <Step n={1} icon={<Share className="size-5" />}>
            Tap the <strong>Share</strong> icon in Safari's toolbar.
          </Step>
          <Step n={2} icon={<SquarePlus className="size-5" />}>
            Scroll down and tap <strong>"Add to Home Screen"</strong>.
          </Step>
          <Step n={3} icon={<Plus className="size-5" />}>
            Tap <strong>"Add"</strong>. {name} then opens from your home screen like any other app.
          </Step>
        </ol>
        <p className="mt-5 text-sm text-slate">Using Chrome or another browser on iOS? Open this page in Safari first.</p>
      </Dialog>
      <Dialog open={dialog === "unsupported"} onClose={() => setDialog(null)} title={`Install ${name}`}>
        <p className="text-slate">Your browser has not offered to install {name} on this page. Try one of these:</p>
        <ul className="mt-3 list-disc space-y-2 pl-5">
          <li><strong>Already installed?</strong> Look for {name} among your apps.</li>
          <li><strong>Android, in Chrome:</strong> open the ⋮ menu and tap <strong>Install app</strong> or <strong>Add to Home screen</strong>.</li>
          <li><strong>Computer, in Chrome or Edge:</strong> use the install icon at the right of the address bar.</li>
          <li><strong>iPhone or iPad:</strong> open this page in Safari.</li>
        </ul>
        <p className="mt-3 text-sm text-slate">Opened this from WhatsApp or another app? Open the page in Chrome or Safari first.</p>
      </Dialog>
    </>
  );
}

function Step({ n, icon, children }: { n: number; icon: React.ReactNode; children: React.ReactNode }) {
  return (
    <li className="flex items-start gap-3">
      <span className="flex size-8 shrink-0 items-center justify-center rounded-full bg-emerald-50 font-bold text-emerald-600">{n}</span>
      <span className="flex items-start gap-2 pt-1">
        <span className="text-navy" aria-hidden>
          {icon}
        </span>
        <span>{children}</span>
      </span>
    </li>
  );
}
