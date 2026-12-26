"use client";

import { AppShell } from "@/components/app-shell";
import { EmptyState } from "@/components/empty-state";
import { useTelegramAccount } from "@/hooks/use-telegram-account";
import { useI18n } from "@/hooks/use-i18n";

export default function Home() {
  const { t } = useI18n();
  const { getAccounts, handleAccountChange, isLoading } = useTelegramAccount();
  const accounts = getAccounts();

  return (
    <AppShell title={t("Overview")}>
      <EmptyState
        isLoadingAccount={isLoading}
        hasAccounts={(accounts ?? []).length > 0}
        accounts={accounts}
        onSelectAccount={handleAccountChange}
      />
    </AppShell>
  );
}
