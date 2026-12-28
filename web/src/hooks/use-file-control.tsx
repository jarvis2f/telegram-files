import { type TelegramFile } from "@/lib/types";
import useSWRMutation from "swr/mutation";
import { POST } from "@/lib/api";
import { toast } from "@/hooks/use-toast";
import { useI18n } from "@/hooks/use-i18n";

export function useFileControl(file: TelegramFile) {
  const { t } = useI18n();
  const { trigger: startDownload, isMutating: starting } = useSWRMutation(
    `/${file.telegramId}/file/start-download`,
    (
      key: string,
      { arg }: { arg: { chatId: number; messageId: number; fileId: number } },
    ) => POST(key, arg),
  );
  const { trigger: cancelDownload, isMutating: cancelling } = useSWRMutation(
    `/${file.telegramId}/file/cancel-download`,
    (key: string, { arg }: { arg: { fileId: number } }) => POST(key, arg),
  );
  const { trigger: togglePauseDownload, isMutating: togglingPause } =
    useSWRMutation(
      `/${file.telegramId}/file/toggle-pause-download`,
      (key: string, { arg }: { arg: { fileId: number; isPaused: boolean } }) =>
        POST(key, arg),
    );
  const { trigger: removeFile, isMutating: removing } = useSWRMutation(
    `/${file.telegramId}/file/remove`,
    (key, { arg }: { arg: { fileId: number; uniqueId: string } }) =>
      POST(key, arg),
  );

  const downloadControl = {
    cancel: (fileId: number) => {
      void cancelDownload({ fileId });
    },
    start: (fileId: number) => {
      if (file) {
        if (file.downloadStatus !== "idle" && file.downloadStatus !== "error") {
          return;
        }
        if (!file.uniqueId || file.uniqueId.trim() === "") {
          toast({
            variant: "error",
            description: t("☹️Sorry, this file cannot be downloaded"),
          });
          return;
        }
        void startDownload({
          chatId: file.chatId,
          messageId: file.messageId,
          fileId,
        });
      }
    },
    togglePause: (fileId: number) => {
      if (file) {
        if (
          file.downloadStatus !== "downloading" &&
          file.downloadStatus !== "paused"
        ) {
          return;
        }
        void togglePauseDownload({
          fileId,
          isPaused: file.downloadStatus === "downloading",
        });
      }
    },
    remove: (fileId: number) => {
      if (file) {
        void removeFile({ fileId, uniqueId: file.uniqueId });
      }
    },
    cancelling,
    starting,
    togglingPause,
    removing,
  };

  return {
    ...downloadControl,
  };
}
