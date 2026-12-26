import { type TelegramFile } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import React from "react";
import { cn } from "@/lib/utils";
import { TooltipWrapper } from "@/components/ui/tooltip";
import { AnimatePresence, motion } from "framer-motion";
import {
  CheckCircle2,
  Clock,
  Download,
  FolderSync,
  Pause,
  XCircle,
} from "lucide-react";
import useIsMobile from "@/hooks/use-is-mobile";
import { useI18n } from "@/hooks/use-i18n";

export const DOWNLOAD_STATUS = {
  idle: {
    icon: Clock,
    className:
      "border border-border bg-muted/80 text-muted-foreground hover:bg-muted",
    text: "Idle",
  },
  downloading: {
    icon: Download,
    className:
      "border border-sky-500/25 bg-sky-500/10 text-sky-700 hover:bg-sky-500/15 dark:border-sky-400/25 dark:bg-sky-400/15 dark:text-sky-300",
    text: "Downloading",
  },
  paused: {
    icon: Pause,
    className:
      "border border-amber-500/25 bg-amber-500/10 text-amber-700 hover:bg-amber-500/15 dark:border-amber-400/25 dark:bg-amber-400/15 dark:text-amber-300",
    text: "Paused",
  },
  completed: {
    icon: CheckCircle2,
    className:
      "border border-emerald-500/25 bg-emerald-500/10 text-emerald-700 hover:bg-emerald-500/15 dark:border-emerald-400/25 dark:bg-emerald-400/15 dark:text-emerald-300",
    text: "Completed",
  },
  error: {
    icon: XCircle,
    className:
      "border border-red-500/25 bg-red-500/10 text-red-700 hover:bg-red-500/15 dark:border-red-400/25 dark:bg-red-400/15 dark:text-red-300",
    text: "Error",
  },
};

export const TRANSFER_STATUS = {
  idle: {
    icon: Clock,
    className:
      "border border-border bg-muted/80 text-muted-foreground hover:bg-muted",
    text: "Idle",
  },
  transferring: {
    icon: FolderSync,
    className:
      "border border-sky-500/25 bg-sky-500/10 text-sky-700 hover:bg-sky-500/15 dark:border-sky-400/25 dark:bg-sky-400/15 dark:text-sky-300",
    text: "Transferring",
  },
  completed: {
    icon: CheckCircle2,
    className:
      "border border-emerald-500/25 bg-emerald-500/10 text-emerald-700 hover:bg-emerald-500/15 dark:border-emerald-400/25 dark:bg-emerald-400/15 dark:text-emerald-300",
    text: "Transferred",
  },
  error: {
    icon: XCircle,
    className:
      "border border-red-500/25 bg-red-500/10 text-red-700 hover:bg-red-500/15 dark:border-red-400/25 dark:bg-red-400/15 dark:text-red-300",
    text: "Transfer Error",
  },
};

export default function FileStatus({
  file,
  className,
}: {
  file: TelegramFile;
  className?: string;
}) {
  const { t } = useI18n();
  const badgeVariants = {
    initial: { opacity: 0, scale: 0.9 },
    animate: {
      opacity: 1,
      scale: 1,
      transition: { type: "spring", stiffness: 300 },
    },
    exit: { opacity: 0, scale: 0.9, transition: { duration: 0.2 } },
  };
  const isMobile = useIsMobile();

  return (
    <div
      className={cn("flex items-center justify-center space-x-2", className)}
    >
      <AnimatePresence>
        {file.transferStatus === "idle" && (
          <motion.div
            key="download-status"
            variants={badgeVariants}
            initial="initial"
            animate="animate"
            exit="exit"
          >
            <TooltipWrapper content={t("Download Status")}>
              <Badge
                className={cn(
                  "h-6 text-xs hover:bg-gray-200",
                  DOWNLOAD_STATUS[file.downloadStatus].className,
                  isMobile && "shadow-none",
                )}
              >
                {t(DOWNLOAD_STATUS[file.downloadStatus].text)}
              </Badge>
            </TooltipWrapper>
          </motion.div>
        )}
        {file.downloadStatus === "completed" &&
          file.transferStatus &&
          file.transferStatus !== "idle" && (
            <motion.div
              key="transfer-status"
              variants={badgeVariants}
              initial="initial"
              animate="animate"
              exit="exit"
            >
              <TooltipWrapper content={t("Transfer Status")}>
                <Badge
                  className={cn(
                    "h-6 text-xs hover:bg-gray-200",
                    TRANSFER_STATUS[file.transferStatus].className,
                  )}
                >
                  {t(TRANSFER_STATUS[file.transferStatus].text)}
                </Badge>
              </TooltipWrapper>
            </motion.div>
          )}
      </AnimatePresence>
    </div>
  );
}
