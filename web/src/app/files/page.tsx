"use client";

import Files from "@/components/files";
import { AppShell } from "@/components/app-shell";
import { useI18n } from "@/hooks/use-i18n";

export default function FilesPage() {
  const { t } = useI18n();
  return (
    <AppShell title={t("All Files")} contentClassName="p-4 md:p-5">
      <Files accountId="-1" chatId="-1" />
    </AppShell>
  );
}
