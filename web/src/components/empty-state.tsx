import { useI18n } from "@/hooks/use-i18n";
import {
  AlertTriangle,
  ArrowRight,
  CheckCircle2,
  Download,
  HardDrive,
  Loader2,
  MessageSquare,
  UserPlus,
  Workflow,
} from "lucide-react";
import { AccountList } from "./account-list";
import { type TelegramAccount } from "@/lib/types";
import { PlatformTelegramIcon } from "@/components/platform-telegram-icon";
import { AccountDialog } from "@/components/account-dialog";
import React from "react";
import { Button } from "@/components/ui/button";
import useSWR from "swr";
import prettyBytes from "pretty-bytes";
import { Card, CardContent } from "./ui/card";
import { useRouter } from "next/navigation";
import { DotmTriangle2 } from "@/components/ui/dotm-triangle-2";

interface EmptyStateProps {
  isLoadingAccount?: boolean;
  hasAccounts: boolean;
  accounts?: TelegramAccount[];
  message?: string;
  onSelectAccount?: (accountId: string) => void;
}

export function EmptyState({
  isLoadingAccount,
  hasAccounts,
  accounts = [],
  message,
  onSelectAccount,
}: EmptyStateProps) {
  const { t } = useI18n();

  if (message) {
    return (
      <div className="flex flex-col items-center text-center">
        <div className="mb-4 flex h-14 w-14 items-center justify-center rounded-2xl border border-border bg-muted/60">
          <MessageSquare className="h-7 w-7 text-muted-foreground" />
        </div>
        <h2 className="mb-1.5 text-xl font-semibold tracking-tight">
          {t(message)}
        </h2>
        <p className="max-w-sm text-sm text-muted-foreground">
          {t(
            "Choose a chat from the dropdown menu above to view and manage its files.",
          )}
        </p>
      </div>
    );
  }

  return (
    <div className="mx-auto flex max-w-6xl flex-col gap-6">
      {/* Compact Console Hero Bar */}
      <div className="flex flex-col gap-4 rounded-xl border border-border bg-card p-5 sm:flex-row sm:items-center sm:justify-between">
        <div className="flex items-center gap-3.5">
          <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-primary/10 text-primary">
            <PlatformTelegramIcon className="size-6" />
          </div>
          <div className="min-w-0">
            <h2 className="text-lg font-semibold tracking-tight">
              {hasAccounts ? t("Select an Account") : t("No Accounts Found")}
            </h2>
            <p className="text-sm text-muted-foreground">
              {hasAccounts
                ? t(
                    "Choose a Telegram account to view and manage your files. You can add more accounts using the button below.",
                  )
                : t(
                    "Add a Telegram account to start managing your files. You can add multiple accounts and switch between them.",
                  )}
            </p>
          </div>
        </div>
        <div className="shrink-0">
          <AccountDialog isAdd={true}>
            <Button>
              <UserPlus className="mr-2 h-4 w-4" />
              {t("Add Account")}
            </Button>
          </AccountDialog>
        </div>
      </div>

      {/* KPI Metrics Row */}
      <AllFiles />

      {isLoadingAccount && (
        <div className="flex items-center justify-center py-10">
          <DotmTriangle2
            size={32}
            dotSize={4}
            speed={1.4}
            opacityBase={0.1}
            opacityMid={0.4}
            opacityPeak={0.95}
            ariaLabel={t("Loading account")}
          />
        </div>
      )}

      {hasAccounts && accounts.length > 0 && onSelectAccount && (
        <section className="space-y-3">
          <div className="flex items-center justify-between">
            <h3 className="text-xs font-medium uppercase tracking-wider text-muted-foreground">
              {t("Accounts")}
            </h3>
            <span className="text-xs text-muted-foreground tabular-nums">
              {accounts.length}
            </span>
          </div>
          <AccountList accounts={accounts} onSelectAccount={onSelectAccount} />
        </section>
      )}
    </div>
  );
}

interface FileCount {
  downloading: number;
  completed: number;
  downloadedSize: number;
}

function AllFiles() {
  const { t } = useI18n();
  const router = useRouter();
  const { data, error, isLoading } = useSWR<FileCount, Error>(`/files/count`);

  if (error) {
    return (
      <Card>
        <CardContent className="flex items-center justify-center gap-2 p-6 text-sm text-destructive">
          <AlertTriangle className="h-4 w-4" />
          {t("Failed to load file counts")}
        </CardContent>
      </Card>
    );
  }

  if (isLoading || !data) {
    return (
      <Card>
        <CardContent className="flex items-center justify-center gap-2 p-6 text-sm text-muted-foreground">
          <Loader2 className="h-4 w-4 animate-spin" />
          {t("Loading file counts...")}
        </CardContent>
      </Card>
    );
  }

  const metrics = [
    {
      label: t("Downloaded"),
      value: data.completed.toLocaleString(),
      icon: CheckCircle2,
      iconClass: "bg-emerald-500/10 text-emerald-600 dark:text-emerald-400",
    },
    {
      label: t("Downloading"),
      value: data.downloading.toLocaleString(),
      icon: Download,
      iconClass: "bg-sky-500/10 text-sky-600 dark:text-sky-400",
    },
    {
      label: t("Size"),
      value: prettyBytes(data.downloadedSize),
      icon: HardDrive,
      iconClass: "bg-violet-500/10 text-violet-600 dark:text-violet-400",
    },
  ];

  return (
    <div className="flex flex-col gap-3">
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
        {metrics.map((metric) => {
          const Icon = metric.icon;
          return (
            <Card key={metric.label} className="transition-colors hover:border-primary/30">
              <CardContent className="flex items-center justify-between p-4">
                <div className="space-y-1">
                  <p className="text-xs font-medium text-muted-foreground">
                    {metric.label}
                  </p>
                  <p className="text-2xl font-semibold tracking-tight tabular-nums">
                    {metric.value}
                  </p>
                </div>
                <div
                  className={`flex h-10 w-10 items-center justify-center rounded-lg ${metric.iconClass}`}
                >
                  <Icon className="h-5 w-5" />
                </div>
              </CardContent>
            </Card>
          );
        })}
      </div>

      <div className="flex flex-wrap items-center justify-end gap-2">
        <Button
          variant="outline"
          size="sm"
          onClick={() => router.push("/automations")}
        >
          <Workflow className="mr-1.5 h-3.5 w-3.5" />
          {t("Automations")}
        </Button>
        <Button
          variant="outline"
          size="sm"
          onClick={() => router.push("/files")}
        >
          {t("All Files")}
          <ArrowRight className="ml-1.5 h-3.5 w-3.5" />
        </Button>
      </div>
    </div>
  );
}
