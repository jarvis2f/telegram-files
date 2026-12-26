"use client";

import React from "react";
import { useSearchParams } from "next/navigation";
import { AppShell } from "@/components/app-shell";
import { EmptyState } from "@/components/empty-state";
import Files from "@/components/files";
import ParseLinkButton from "@/components/parse-link";
import AccountSelect from "@/components/account-select";
import ChatSelect from "@/components/chat-select";
import AutomationDialog from "@/components/automation-dialog";
import { SettingsDialog } from "@/components/settings-dialog";
import { PlatformBindingShortcut } from "@/components/platform-binding-shortcut";
import { useTelegramAccount } from "@/hooks/use-telegram-account";
import { useI18n } from "@/hooks/use-i18n";

export default function AccountPage() {
  const { t } = useI18n();
  const useTelegramAccountProps = useTelegramAccount();
  const searchParams = useSearchParams();
  const accountId = searchParams.get("id");
  const chatId = searchParams.get("chatId");
  const messageThreadId = searchParams.get("messageThreadId")
    ? Number(searchParams.get("messageThreadId"))
    : undefined;
  const link = searchParams.get("link") ?? undefined;

  return (
    <AppShell
      headerLeft={
        <div className="flex min-w-0 flex-1 items-center gap-2">
          <div className="min-w-0 max-w-[180px] md:max-w-[220px]">
            <AccountSelect {...useTelegramAccountProps} />
          </div>
          <div className="hidden min-w-0 max-w-[260px] flex-1 sm:block">
            <ChatSelect disabled={!useTelegramAccountProps.accountId} />
          </div>
        </div>
      }
      headerRight={
        <div className="flex items-center gap-1.5">
          {!messageThreadId && <AutomationDialog />}
          <PlatformBindingShortcut />
          <SettingsDialog />
        </div>
      }
      contentClassName="p-4 md:p-5"
    >
      {/* Mobile chat switcher */}
      <div className="mb-3 sm:hidden">
        <ChatSelect disabled={!useTelegramAccountProps.accountId} />
      </div>

      {(accountId && chatId) || (accountId && link) ? (
        <Files
          accountId={accountId}
          chatId={chatId ?? "-1"}
          messageThreadId={messageThreadId}
          link={link}
        />
      ) : (
        <div className="flex min-h-[60vh] flex-col items-center justify-center gap-4">
          <EmptyState
            hasAccounts={true}
            message={t("Select a chat to view files")}
          />
          {accountId && <ParseLinkButton accountId={accountId} />}
        </div>
      )}
    </AppShell>
  );
}
