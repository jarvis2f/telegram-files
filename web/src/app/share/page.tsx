"use client";

import { Network } from "lucide-react";
import { PlatformBinding } from "@/components/platform-binding";
import { PublishedResources } from "@/components/published-resources";
import { SharePublicationRules } from "@/components/share-publication-rules";
import { AppShell } from "@/components/app-shell";
import { useI18n } from "@/hooks/use-i18n";

export default function SharePage() {
  const { t } = useI18n();

  return (
    <AppShell title={t("Sharing")}>
      <div className="mx-auto flex max-w-6xl flex-col gap-6">
        <section className="flex flex-col gap-2">
          <div className="flex items-center gap-2 text-xs font-medium uppercase tracking-wider text-muted-foreground">
            <Network className="h-3.5 w-3.5" aria-hidden="true" />
            {t("Telegram Seed control plane")}
          </div>
          <h2 className="max-w-2xl text-2xl font-semibold tracking-tight md:text-3xl">
            {t("Platform node binding")}
          </h2>
          <p className="max-w-2xl text-sm text-muted-foreground">
            {t(
              "Give this installation an independent identity for heartbeats and future share tasks.",
            )}
          </p>
        </section>

        <PlatformBinding />
        <SharePublicationRules />
        <PublishedResources />
      </div>
    </AppShell>
  );
}
