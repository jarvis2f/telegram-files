"use client";
import React from "react";
import { cn } from "@/lib/utils";
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { type TelegramChat } from "@/lib/types";
import { useI18n } from "@/hooks/use-i18n";

interface AutoDownloadButtonProps
  extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  auto?: TelegramChat["auto"];
}

const AutomationButton = React.forwardRef<
  HTMLButtonElement,
  AutoDownloadButtonProps
>(({ auto, className, ...props }, ref) => {
  const { t } = useI18n();
  const autoEnabled = Boolean(
    auto &&
      (auto.preload.enabled || auto.download.enabled || auto.transfer.enabled),
  );
  const allEnabled = Boolean(
    auto?.preload.enabled && auto.download.enabled && auto.transfer.enabled,
  );

  return (
    <TooltipProvider>
      <Tooltip>
        <TooltipTrigger asChild>
          <button
            ref={ref}
            type="button"
            className={cn(
              "inline-flex h-8 shrink-0 cursor-pointer items-center justify-center gap-1.5 whitespace-nowrap rounded-full border px-2.5 text-xs font-medium transition-colors",
              autoEnabled
                ? allEnabled
                  ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 hover:bg-emerald-500/15 dark:text-emerald-300"
                  : "border-sky-500/30 bg-sky-500/10 text-sky-700 hover:bg-sky-500/15 dark:text-sky-300"
                : "border-border bg-muted/60 text-muted-foreground hover:border-rose-500/30 hover:bg-rose-500/10 hover:text-rose-700 dark:hover:text-rose-300",
              className,
            )}
            {...props}
          >
            <span
              className={cn(
                "h-2 w-2 shrink-0 rounded-full",
                autoEnabled
                  ? allEnabled
                    ? "animate-pulse bg-emerald-500"
                    : "animate-pulse bg-sky-500"
                  : "bg-rose-500",
              )}
              aria-hidden="true"
            />
            <span>{autoEnabled ? t("Running") : t("Stopped")}</span>
          </button>
        </TooltipTrigger>
        <TooltipContent>
          {autoEnabled
            ? t(
                "Automation is enabled, you can disable it by clicking the button",
              )
            : t(
                "Automation is disabled, you can enable it by clicking the button",
              )}
        </TooltipContent>
      </Tooltip>
    </TooltipProvider>
  );
});

AutomationButton.displayName = "AutoDownloadButton";

export { AutomationButton };
