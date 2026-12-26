"use client";

import { AutomationOverview } from "@/components/automation-overview";
import { AppShell } from "@/components/app-shell";
import { useI18n } from "@/hooks/use-i18n";

export default function AutomationsPage() {
  const { t } = useI18n();

  return (
    <AppShell title={t("Automation Overview")}>
      <div className="mx-auto max-w-6xl">
        <AutomationOverview />
      </div>
    </AppShell>
  );
}
