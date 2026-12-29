import { type DownloadStatus, type TelegramFile } from "@/lib/types";
import { useFileControl } from "@/hooks/use-file-control";
import { Button } from "@/components/ui/button";
import {
  CircleStop,
  Download,
  Link2Off,
  LoaderCircle,
  MessageCircle,
  Pause,
  Play,
  RotateCcw,
  Trash2,
  X,
} from "lucide-react";
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
  TooltipWrapper,
} from "@/components/ui/tooltip";
import { type ReactNode, useState } from "react";
import { cn } from "@/lib/utils";
import prettyBytes from "pretty-bytes";
import { AnimatePresence, motion } from "framer-motion";
import { useRouter } from "next/navigation";
import { useTelegramMethod } from "@/hooks/use-telegram-method";
import { toast } from "@/hooks/use-toast";
import { useMaybeTelegramChat } from "@/hooks/use-telegram-chat";
import { useSettings } from "@/hooks/use-settings";
import { useI18n } from "@/hooks/use-i18n";

interface ActionButtonProps {
  tooltipText: string;
  icon: ReactNode;
  onClick: () => void;
  loading: boolean;
  isMobile?: boolean;
  tone?: "default" | "primary" | "danger";
}

const ActionButton = ({
  tooltipText,
  icon,
  onClick,
  loading,
  isMobile,
  tone = "default",
}: ActionButtonProps) => (
  <Tooltip>
    <TooltipTrigger asChild>
      <span className="inline-flex">
        <Button
          variant="ghost"
          size="icon"
          aria-label={tooltipText}
          className={cn(
            "size-7 rounded-md text-muted-foreground shadow-none transition-colors duration-150 focus-visible:ring-2",
            isMobile && "size-8 rounded-lg",
            tone === "primary" &&
              "text-blue-600 hover:bg-blue-500/10 hover:text-blue-700 dark:text-blue-400 dark:hover:text-blue-300",
            tone === "danger" &&
              "hover:bg-destructive/10 hover:text-destructive",
          )}
          onClick={onClick}
          disabled={loading}
        >
          {loading ? <LoaderCircle className="animate-spin" /> : icon}
        </Button>
      </span>
    </TooltipTrigger>
    <TooltipContent>
      <p>{tooltipText}</p>
    </TooltipContent>
  </Tooltip>
);

export default function FileControl({
  file,
  downloadSpeed,
  hovered,
  isMobile,
}: {
  file: TelegramFile;
  downloadSpeed?: number;
  hovered?: boolean;
  isMobile?: boolean;
}) {
  const { t, locale } = useI18n();
  const router = useRouter();
  const { executeMethod, isMethodExecuting } = useTelegramMethod();
  const { settings } = useSettings();
  const { chat } = useMaybeTelegramChat() ?? {};
  const [deleteConfirmOpen, setDeleteConfirmOpen] = useState(false);
  const showDownloadInfo =
    !hovered &&
    !file.originalDeleted &&
    (file.downloadStatus === "downloading" || file.downloadStatus === "paused");
  const iconSize = isMobile ? "!size-3.5" : "size-4";

  const {
    start,
    starting,
    togglePause,
    togglingPause,
    cancel,
    cancelling,
    remove,
    removing,
  } = useFileControl(file);

  const removeBtnProps: ActionButtonProps = {
    onClick: () => setDeleteConfirmOpen(true),
    tooltipText: t("Remove local file"),
    icon: <Trash2 className={iconSize} />,
    loading: removing,
    tone: "danger",
  };

  const replyBtnProps: ActionButtonProps = {
    onClick: () => {
      if (file.threadChatId !== 0 && file.messageThreadId !== 0) {
        router.push(
          `/accounts?id=${file.telegramId}&chatId=${file.threadChatId}&messageThreadId=${file.messageThreadId}`,
        );
        return;
      } else {
        void executeMethod({
          data: {
            chatId: file.chatId,
            messageId: file.messageId,
          },
          method: "GetMessageThread",
        })
          .then((result) => {
            if (!result) {
              toast({
                variant: "error",
                description: t("Failed to get message thread"),
              });
              return;
            }
            const { chatId, messageThreadId } = result as {
              chatId: number;
              messageThreadId: number;
            };
            router.push(
              `/accounts?id=${file.telegramId}&chatId=${chatId}&messageThreadId=${messageThreadId}`,
            );
          })
          .catch(() => {
            toast({
              variant: "error",
              description: t("Failed to get message thread"),
            });
          });
      }
    },
    tooltipText: t("View Comments"),
    icon: <MessageCircle className={iconSize} />,
    loading: isMethodExecuting,
  };

  const statusMapping: Record<DownloadStatus, ActionButtonProps[]> = {
    idle: [
      {
        onClick: () => start(file.id),
        tooltipText: t("Start Download"),
        icon: <Download className={iconSize} />,
        loading: starting,
        tone: "primary",
      },
    ],
    error: [
      {
        onClick: () => start(file.id),
        tooltipText: t("Retry"),
        icon: <RotateCcw className={iconSize} />,
        loading: starting,
        tone: "primary",
      },
    ],
    downloading: [
      {
        onClick: () => togglePause(file.id),
        tooltipText: t("Pause"),
        icon: <Pause className={iconSize} />,
        loading: togglingPause,
        tone: "primary",
      },
      {
        onClick: () => cancel(file.id),
        tooltipText: t("Cancel download"),
        icon: <CircleStop className={iconSize} />,
        loading: cancelling,
        tone: "danger",
      },
    ],
    paused: [
      {
        onClick: () => togglePause(file.id),
        tooltipText: t("Resume"),
        icon: <Play className={iconSize} />,
        loading: togglingPause,
        tone: "primary",
      },
      {
        onClick: () => cancel(file.id),
        tooltipText: t("Cancel download"),
        icon: <CircleStop className={iconSize} />,
        loading: cancelling,
        tone: "danger",
      },
    ],
    completed: [removeBtnProps],
  };

  const showReplyAction = chat?.type === "channel" && file.hasReply;
  const statusActions: ActionButtonProps[] = statusMapping[file.downloadStatus];
  const controlRailClass = cn(
    "flex w-fit items-center gap-0.5",
    isMobile && "gap-1",
  );

  const actionButtons = file.originalDeleted ? (
    <div
      className={cn("flex w-full justify-center", isMobile && "justify-end")}
    >
      <div
        className={controlRailClass}
        onClick={(event) => {
          event.preventDefault();
          event.stopPropagation();
        }}
      >
        <TooltipWrapper content={t("Missing Original Message")}>
          <span
            role="img"
            aria-label={t("Missing original message")}
            className="flex size-7 items-center justify-center rounded-lg bg-amber-500/10 text-amber-700 dark:text-amber-400"
          >
            <Link2Off className={iconSize} />
          </span>
        </TooltipWrapper>
        {deleteConfirmOpen ? (
          <div
            className="flex items-center gap-1 duration-150 animate-in fade-in zoom-in-95"
            onClick={(event) => {
              event.preventDefault();
              event.stopPropagation();
            }}
          >
            <Button
              size="sm"
              variant="destructive"
              className="h-7 px-2 text-xs font-medium"
              disabled={removing}
              onClick={async (event) => {
                event.preventDefault();
                event.stopPropagation();
                await remove(file.id);
                setDeleteConfirmOpen(false);
              }}
            >
              {removing ? (
                <LoaderCircle className="h-3 w-3 animate-spin" />
              ) : (
                t("Delete?")
              )}
            </Button>
            <Button
              size="icon"
              variant="ghost"
              className="size-7 text-muted-foreground hover:text-foreground"
              disabled={removing}
              aria-label={t("Cancel")}
              onClick={(event) => {
                event.preventDefault();
                event.stopPropagation();
                setDeleteConfirmOpen(false);
              }}
            >
              <X className="size-3.5" />
            </Button>
          </div>
        ) : (
          <ActionButton isMobile={isMobile} {...removeBtnProps} />
        )}
      </div>
    </div>
  ) : (
    <div
      className={cn(
        "flex w-full justify-center transition-opacity duration-150",
        isMobile && "justify-end",
        !isMobile && !hovered && file.downloadStatus === "completed"
          ? "opacity-40"
          : "opacity-100",
      )}
    >
      <div
        className={controlRailClass}
        onClick={(event) => {
          event.preventDefault();
          event.stopPropagation();
        }}
      >
        {showReplyAction && (
          <ActionButton isMobile={isMobile} {...replyBtnProps} />
        )}
        {statusActions.map((btnProps) => {
          const isDeleteBtn = btnProps === removeBtnProps;
          if (isDeleteBtn && deleteConfirmOpen) {
            return (
              <div
                key="delete-confirm-inline"
                className="flex items-center gap-1 duration-150 animate-in fade-in zoom-in-95"
                onClick={(event) => {
                  event.preventDefault();
                  event.stopPropagation();
                }}
              >
                <Button
                  size="sm"
                  variant="destructive"
                  className="h-7 px-2 text-xs font-medium"
                  disabled={removing}
                  onClick={async (event) => {
                    event.preventDefault();
                    event.stopPropagation();
                    await remove(file.id);
                    setDeleteConfirmOpen(false);
                  }}
                >
                  {removing ? (
                    <LoaderCircle className="h-3 w-3 animate-spin" />
                  ) : (
                    t("Delete?")
                  )}
                </Button>
                <Button
                  size="icon"
                  variant="ghost"
                  className="size-7 text-muted-foreground hover:text-foreground"
                  disabled={removing}
                  aria-label={t("Cancel")}
                  onClick={(event) => {
                    event.preventDefault();
                    event.stopPropagation();
                    setDeleteConfirmOpen(false);
                  }}
                >
                  <X className="size-3.5" />
                </Button>
              </div>
            );
          }
          return (
            <ActionButton
              key={btnProps.tooltipText}
              isMobile={isMobile}
              {...btnProps}
            />
          );
        })}
      </div>
    </div>
  );

  if (isMobile) {
    return <TooltipProvider>{actionButtons}</TooltipProvider>;
  }

  return (
    <TooltipProvider>
      <div className="relative h-8 overflow-hidden">
        <AnimatePresence mode="wait">
          {showDownloadInfo ? (
            <motion.div
              key="downloadInfo"
              initial={{ y: 20, opacity: 0 }}
              animate={{ y: 0, opacity: 1 }}
              exit={{ y: -20, opacity: 0 }}
              transition={{ duration: 0.2, ease: "easeOut" }}
              className="absolute flex h-full w-full items-center justify-center"
            >
              <span className="text-nowrap text-xs">
                {file.downloadStatus === "downloading" && downloadSpeed
                  ? `${prettyBytes(downloadSpeed, { locale, bits: settings?.speedUnits === "bits" })}/s`
                  : prettyBytes(file.downloadedSize, { locale })}
              </span>
            </motion.div>
          ) : (
            <motion.div
              key="actionButtons"
              initial={{ y: 20, opacity: 0 }}
              animate={{ y: 0, opacity: 1 }}
              exit={{ y: -20, opacity: 0 }}
              transition={{ duration: 0.2, ease: "easeOut" }}
              className="absolute flex h-full w-full items-center justify-center"
            >
              {actionButtons}
            </motion.div>
          )}
        </AnimatePresence>
      </div>
    </TooltipProvider>
  );
}

export function MobileFileControl({ file }: { file: TelegramFile }) {
  const { t } = useI18n();
  const [confirmingDelete, setConfirmingDelete] = useState(false);
  const {
    start,
    starting,
    togglePause,
    togglingPause,
    cancel,
    cancelling,
    remove,
    removing,
  } = useFileControl(file);
  const canStart =
    file.downloadStatus === "idle" || file.downloadStatus === "error";
  const isActive =
    file.downloadStatus === "downloading" || file.downloadStatus === "paused";
  const buttonClassName = "h-10 flex-1 rounded-xl font-medium";

  return (
    <div className="flex w-full items-center gap-2">
      {canStart && (
        <Button
          className={buttonClassName}
          onClick={() => start(file.id)}
          disabled={starting}
        >
          {starting ? (
            <LoaderCircle className="animate-spin" />
          ) : file.downloadStatus === "error" ? (
            <RotateCcw />
          ) : (
            <Download />
          )}
          <span>
            {file.downloadStatus === "error" ? t("Retry") : t("Download")}
          </span>
        </Button>
      )}
      {isActive && (
        <>
          <Button
            className={buttonClassName}
            onClick={() => togglePause(file.id)}
            disabled={togglingPause}
          >
            {togglingPause ? (
              <LoaderCircle className="animate-spin" />
            ) : file.downloadStatus === "downloading" ? (
              <Pause />
            ) : (
              <Play />
            )}
            <span>
              {file.downloadStatus === "downloading" ? t("Pause") : t("Resume")}
            </span>
          </Button>
          <Button
            variant="outline"
            className={cn(
              buttonClassName,
              "text-destructive hover:border-destructive/30 hover:bg-destructive/10 hover:text-destructive",
            )}
            onClick={() => cancel(file.id)}
            disabled={cancelling}
          >
            {cancelling ? (
              <LoaderCircle className="animate-spin" />
            ) : (
              <CircleStop />
            )}
            <span>{t("Cancel")}</span>
          </Button>
        </>
      )}
      {file.downloadStatus === "completed" &&
        (confirmingDelete ? (
          <div
            className="flex flex-1 items-center gap-2 duration-150 animate-in fade-in zoom-in-95"
            onClick={(e) => {
              e.preventDefault();
              e.stopPropagation();
            }}
          >
            <Button
              variant="destructive"
              className={cn(
                buttonClassName,
                "bg-destructive text-destructive-foreground hover:bg-destructive/90",
              )}
              onClick={async (e) => {
                e.preventDefault();
                e.stopPropagation();
                await remove(file.id);
                setConfirmingDelete(false);
              }}
              disabled={removing}
            >
              {removing ? (
                <LoaderCircle className="mr-1.5 h-4 w-4 animate-spin" />
              ) : (
                <Trash2 className="mr-1.5 h-4 w-4" />
              )}
              <span>{t("Confirm Delete")}</span>
            </Button>
            <Button
              variant="outline"
              size="icon"
              className="h-10 w-10 flex-shrink-0 rounded-xl"
              aria-label={t("Cancel")}
              onClick={(e) => {
                e.preventDefault();
                e.stopPropagation();
                setConfirmingDelete(false);
              }}
              disabled={removing}
            >
              <X className="h-4 w-4" />
            </Button>
          </div>
        ) : (
          <Button
            variant="outline"
            className={cn(
              buttonClassName,
              "text-destructive hover:border-destructive/30 hover:bg-destructive/10 hover:text-destructive",
            )}
            onClick={(e) => {
              e.preventDefault();
              e.stopPropagation();
              setConfirmingDelete(true);
            }}
            disabled={removing}
          >
            {removing ? <LoaderCircle className="animate-spin" /> : <Trash2 />}
            <span>{t("Remove local file")}</span>
          </Button>
        ))}
    </div>
  );
}
