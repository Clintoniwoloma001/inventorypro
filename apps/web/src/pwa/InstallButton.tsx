import clsx from "clsx";
import { Download, Share, SquarePlus, Plus } from "lucide-react";
import { useState } from "react";
import { Button, Dialog } from "../components/ui";
import { promptInstall, useInstallMode } from "./install";

/** "Install the App Here". Hidden once InventryPro runs as an installed app. */
export function InstallButton({ className, variant = "secondary", block }: { className?: string; variant?: "secondary" | "primary" | "navy" | "ghost"; block?: boolean }) {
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
        Install the App Here
      </Button>
      <Dialog open={dialog === "ios"} onClose={() => setDialog(null)} title="Install InventryPro on your iPhone or iPad">
        <ol className="space-y-4">
          <Step n={1} icon={<Share className="size-5" />}>
            Tap the <strong>Share</strong> icon in Safari's toolbar.
          </Step>
          <Step n={2} icon={<SquarePlus className="size-5" />}>
            Scroll down and tap <strong>"Add to Home Screen"</strong>.
          </Step>
          <Step n={3} icon={<Plus className="size-5" />}>
            Tap <strong>"Add"</strong>. InventryPro then opens from your home screen like any other app.
          </Step>
        </ol>
        <p className="mt-5 text-sm text-slate">Using Chrome or another browser on iOS? Open this page in Safari first.</p>
      </Dialog>
      <Dialog open={dialog === "unsupported"} onClose={() => setDialog(null)} title="Install InventryPro">
        <p className="text-slate">
          This browser does not offer app installation from a web page. To install InventryPro, open it in <strong>Chrome</strong> or{" "}
          <strong>Edge</strong> on a computer or Android phone, or in <strong>Safari</strong> on an iPhone or iPad, then choose{" "}
          <strong>Install the App Here</strong> again.
        </p>
        <p className="mt-3 text-sm text-slate">If you have just dismissed the install offer, your browser may wait a while before offering it again.</p>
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
