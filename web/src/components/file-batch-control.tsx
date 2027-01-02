import { Button } from "@/components/ui/button";
import {
  Download,
  FileX,
  LoaderCircle,
  Pause,
  SquareX,
  StepForward,
} from "lucide-react";
import React, { useState } from "react";
import useSWRMutation from "swr/mutation";
import { POST } from "@/lib/api";
import {
  type BatchFailure,
  type BatchResult,
  type TelegramFile,
} from "@/lib/types";
import { TooltipWrapper } from "@/components/ui/tooltip";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "./ui/dialog";
import { toast } from "@/hooks/use-toast";
import { BatchFileTags } from "@/components/file-tags";
import { useI18n } from "@/hooks/use-i18n";

interface FileBatchControlProps {
  selectedFiles: Set<number>;
  setSelectedFiles: (files: Set<number>) => void;
  files: TelegramFile[];
  updateField?: (
    uniqueId: string,
    patch: Partial<TelegramFile>,
  ) => Promise<void>;
}

function fileIds(files: TelegramFile[], failed: BatchFailure[]): Set<number> {
  const uniqueIds = new Set(failed.map(({ uniqueId }) => uniqueId));
  return new Set(
    files.filter((file) => uniqueIds.has(file.uniqueId)).map(({ id }) => id),
  );
}

export default function FileBatchControl({
  selectedFiles,
  setSelectedFiles,
  files,
  updateField,
}: FileBatchControlProps) {
  const { t } = useI18n();
  const selectedFileObjects = Array.from(selectedFiles)
    .map((id) => files.find((f) => f.id === id))
    .filter(Boolean) as TelegramFile[];

  // Calculate counts for different file states
  const downloadableCounts = selectedFileObjects.filter(
    (file) => file.downloadStatus === "idle" || file.downloadStatus === "error",
  ).length;
  const pausableCounts = selectedFileObjects.filter(
    (file) => file.downloadStatus === "downloading",
  ).length;
  const continuableCounts = selectedFileObjects.filter(
    (file) => file.downloadStatus === "paused",
  ).length;
  const cancelDownloadCounts = selectedFileObjects.filter(
    (file) =>
      file.downloadStatus === "downloading" || file.downloadStatus === "paused",
  ).length;
  const deletableCounts = selectedFileObjects.filter(
    (file) => file.downloadStatus === "completed",
  ).length;
  const loadedFiles = selectedFileObjects.filter((file) => file.loaded);

  const controlButtons = [
    {
      url: "/files/start-download-multiple",
      label: "Download",
      tooltip: t("Download {count} selected files", {
        count: downloadableCounts,
      }),
      icon: <Download className="mr-2 h-4 w-4" />,
      filter: (file: TelegramFile) =>
        file.downloadStatus === "idle" || file.downloadStatus === "error",
      validCount: downloadableCounts,
      showConfirm: downloadableCounts > 5,
    },
    {
      url: "/files/toggle-pause-download-multiple",
      label: "Continue",
      tooltip: t("Continue {count} paused downloads", {
        count: continuableCounts,
      }),
      className: "bg-green-500 hover:bg-green-600 text-white",
      icon: <StepForward className="mr-2 h-4 w-4" />,
      filter: (file: TelegramFile) => file.downloadStatus === "paused",
      validCount: continuableCounts,
      showConfirm: false,
      extra: { isPaused: false },
    },
    {
      url: "/files/toggle-pause-download-multiple",
      label: "Pause",
      tooltip: t("Pause {count} active downloads", { count: pausableCounts }),
      className: "bg-yellow-500 hover:bg-yellow-600 text-white",
      icon: <Pause className="mr-2 h-4 w-4" />,
      filter: (file: TelegramFile) => file.downloadStatus === "downloading",
      validCount: pausableCounts,
      showConfirm: false,
      extra: { isPaused: true },
    },
    {
      url: "/files/cancel-download-multiple",
      label: "Cancel",
      tooltip: t("Cancel {count} active downloads", {
        count: cancelDownloadCounts,
      }),
      className: "bg-red-500 hover:bg-red-600 text-white",
      icon: <SquareX className="mr-2 h-4 w-4" />,
      filter: (file: TelegramFile) =>
        file.downloadStatus === "downloading" ||
        file.downloadStatus === "paused",
      validCount: cancelDownloadCounts,
      showConfirm: true,
    },
    {
      url: "/files/remove-multiple",
      label: "Delete",
      tooltip: t("Delete {count} completed files", { count: deletableCounts }),
      className: "bg-red-500 hover:bg-red-600 text-white",
      icon: <FileX className="mr-2 h-4 w-4" />,
      filter: (file: TelegramFile) => file.downloadStatus === "completed",
      validCount: deletableCounts,
      showConfirm: true,
    },
  ];

  const handleTagsUpdate = (tags: string[], failed: BatchFailure[]) => {
    if (!updateField) return;

    const failedIds = fileIds(files, failed);
    loadedFiles
      .filter((file) => !failedIds.has(file.id))
      .forEach((file) => {
        void updateField(file.uniqueId, { tags: tags.join(",") });
      });
    setSelectedFiles(failedIds);

    const [firstFailure] = failed;
    if (firstFailure) {
      toast({
        description: t("{count} files processed, {failed} failed: {error}", {
          count: loadedFiles.length - failed.length,
          failed: failed.length,
          error: firstFailure.error,
        }),
        variant: "warning",
      });
    }
  };

  // Filter buttons to only show those that have at least one valid file
  const visibleButtons = controlButtons.filter(
    (button) => button.validCount > 0,
  );

  return (
    <>
      {selectedFiles.size > 0 && (
        <div className="flex flex-col rounded-lg bg-muted/50 p-4 transition-all duration-300 animate-in slide-in-from-bottom-2 md:flex-row md:items-center md:justify-between">
          <span className="mb-3 text-sm font-medium md:mb-0">
            {t(
              selectedFiles.size === 1
                ? "{count} file selected"
                : "{count} files selected",
              { count: selectedFiles.size },
            )}
          </span>
          <div className="flex flex-wrap gap-2">
            {loadedFiles.length > 0 && (
              <BatchFileTags
                files={loadedFiles}
                onTagsUpdate={handleTagsUpdate}
              />
            )}
            {visibleButtons.map((button) => (
              <ControlButton
                key={button.label}
                selectedFiles={selectedFiles}
                setSelectedFiles={setSelectedFiles}
                files={files}
                {...button}
              />
            ))}
            <Button
              size="sm"
              variant="outline"
              onClick={() => setSelectedFiles(new Set())}
            >
              {t("Clear Selection")}
            </Button>
          </div>
        </div>
      )}
    </>
  );
}

interface ControlButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  url: string;
  label: string;
  icon: React.ReactNode;
  tooltip: string;
  className?: string;
  extra?: Record<string, any>;
  filter: (file: TelegramFile) => boolean;
  validCount: number;
  showConfirm: boolean;
  selectedFiles: Set<number>;
  setSelectedFiles: (files: Set<number>) => void;
  files: TelegramFile[];
}

function ControlButton({
  url,
  label,
  icon,
  tooltip,
  className,
  extra,
  filter,
  validCount,
  showConfirm,
  selectedFiles,
  setSelectedFiles,
  files,
}: ControlButtonProps) {
  const { t } = useI18n();
  const [confirmDialogOpen, setConfirmDialogOpen] = useState(false);

  const selectedFileObjects = Array.from(selectedFiles)
    .map((id) => files.find((f) => f.id === id))
    .filter(Boolean) as TelegramFile[];

  // Calculate valid and invalid files based on the filter
  const validFiles = selectedFileObjects.filter(filter);
  const invalidCount = selectedFiles.size - validFiles.length;

  const defaultFileMapper = (file: TelegramFile): Record<string, unknown> => ({
    telegramId: file.telegramId ?? 0,
    chatId: file.chatId ?? 0,
    messageId: file.messageId ?? 0,
    fileId: file.id ?? 0,
    uniqueId: file.uniqueId,
  });

  const { trigger, isMutating } = useSWRMutation(
    url,
    (
      key,
      {
        arg,
      }: {
        arg: {
          files: Array<Record<string, unknown>>;
        } & Record<string, any>;
      },
    ): Promise<BatchResult> => POST(key, arg),
    {
      throwOnError: false,
      onSuccess: ({ succeeded, failed }) => {
        setSelectedFiles(fileIds(files, failed));
        const [firstFailure] = failed;
        toast({
          title: t("{action} action completed", { action: t(label) }),
          description: firstFailure
            ? t("{count} files processed, {failed} failed: {error}", {
                count: succeeded,
                failed: failed.length,
                error: firstFailure.error,
              })
            : t("Successfully processed {count} files.", { count: succeeded }),
          variant: firstFailure ? "warning" : "success",
        });
      },
    },
  );

  const handleAction = () => {
    const mappedFiles = validFiles.map(defaultFileMapper);
    if (mappedFiles.length === 0) {
      toast({
        variant: "error",
        description: t("No valid files to process."),
      });
      return;
    }
    void trigger({
      files: mappedFiles,
      ...extra,
    });
    setConfirmDialogOpen(false);
  };

  const handleClick = () => {
    if (showConfirm) {
      setConfirmDialogOpen(true);
    } else {
      handleAction();
    }
  };

  return (
    <>
      <TooltipWrapper content={tooltip}>
        <Button
          size="sm"
          className={className}
          onClick={handleClick}
          disabled={validCount === 0 || isMutating}
        >
          {isMutating ? (
            <LoaderCircle
              className="mr-2 h-4 w-4 animate-spin"
              style={{ strokeWidth: "0.8px" }}
            />
          ) : (
            <>
              {icon}
              {t(label)} {validCount > 0 && `(${validCount})`}
            </>
          )}
        </Button>
      </TooltipWrapper>

      <Dialog open={confirmDialogOpen} onOpenChange={setConfirmDialogOpen}>
        <DialogContent className="max-w-xl sm:max-w-md">
          <DialogHeader className="space-y-2">
            <DialogTitle className="text-center text-xl font-semibold">
              {t("Confirm {action} Action", { action: t(label) })}
            </DialogTitle>
            <div className="flex justify-center">
              {label === "Delete" ? (
                <div className="rounded-full bg-red-100 p-3 dark:bg-red-900/30">
                  <FileX className="h-6 w-6 text-red-600 dark:text-red-400" />
                </div>
              ) : label === "Cancel" ? (
                <div className="rounded-full bg-red-100 p-3 dark:bg-red-900/30">
                  <SquareX className="h-6 w-6 text-red-600 dark:text-red-400" />
                </div>
              ) : label === "Download" ? (
                <div className="rounded-full bg-blue-100 p-3 dark:bg-blue-900/30">
                  <Download className="h-6 w-6 text-blue-600 dark:text-blue-400" />
                </div>
              ) : label === "Continue" ? (
                <div className="rounded-full bg-green-100 p-3 dark:bg-green-900/30">
                  <StepForward className="h-6 w-6 text-green-600 dark:text-green-400" />
                </div>
              ) : (
                <div className="rounded-full bg-yellow-100 p-3 dark:bg-yellow-900/30">
                  <Pause className="h-6 w-6 text-yellow-600 dark:text-yellow-400" />
                </div>
              )}
            </div>
          </DialogHeader>

          <div className="pb-6 pt-2">
            <p className="mb-3 text-center text-sm text-muted-foreground">
              {t("Are you sure you want to {action} the selected files?", {
                action: t(label.toLowerCase()),
              })}
            </p>

            <div className="mt-4 flex flex-col gap-3">
              {validCount > 0 && (
                <div className="overflow-hidden rounded-lg border border-green-200 dark:border-green-800">
                  <div className="border-b border-green-200 bg-green-50 px-4 py-2 dark:border-green-800 dark:bg-green-900/20">
                    <span className="text-sm font-medium text-green-800 dark:text-green-300">
                      {t("Files to process")}
                    </span>
                  </div>
                  <div className="flex items-center bg-white p-4 dark:bg-background">
                    <div className="mr-3 flex h-8 w-8 items-center justify-center rounded-full bg-green-100 dark:bg-green-900/30">
                      <span className="text-sm font-semibold text-green-700 dark:text-green-300">
                        {validCount}
                      </span>
                    </div>
                    <div>
                      <p className="text-sm font-medium">
                        {t(
                          validCount === 1
                            ? "{count} file will be processed"
                            : "{count} files will be processed",
                          { count: validCount },
                        )}
                      </p>
                      <p className="mt-0.5 text-xs text-muted-foreground">
                        {t(
                          "These files are in the correct state for this operation",
                        )}
                      </p>
                    </div>
                  </div>
                </div>
              )}

              {invalidCount > 0 && (
                <div className="overflow-hidden rounded-lg border border-red-200 dark:border-red-800">
                  <div className="border-b border-red-200 bg-red-50 px-4 py-2 dark:border-red-800 dark:bg-red-900/20">
                    <span className="text-sm font-medium text-red-800 dark:text-red-300">
                      {t("Files that will be skipped")}
                    </span>
                  </div>
                  <div className="flex items-center bg-white p-4 dark:bg-background">
                    <div className="mr-3 flex h-8 w-8 items-center justify-center rounded-full bg-red-100 dark:bg-red-900/30">
                      <span className="text-sm font-semibold text-red-700 dark:text-red-300">
                        {invalidCount}
                      </span>
                    </div>
                    <div>
                      <p className="text-sm font-medium">
                        {t(
                          invalidCount === 1
                            ? "{count} file cannot be processed"
                            : "{count} files cannot be processed",
                          { count: invalidCount },
                        )}
                      </p>
                      <p className="mt-0.5 text-xs text-muted-foreground">
                        {t(
                          "These files are in an incompatible state for this operation",
                        )}
                      </p>
                    </div>
                  </div>
                </div>
              )}
            </div>
          </div>

          <DialogFooter className="gap-3 sm:justify-center">
            <DialogClose asChild>
              <Button variant="outline" className="min-w-24">
                {t("Cancel")}
              </Button>
            </DialogClose>
            <Button
              onClick={handleAction}
              className={`min-w-24 ${
                label === "Delete" || label === "Cancel"
                  ? "bg-red-500 text-white hover:bg-red-600"
                  : label === "Continue"
                    ? "bg-green-500 text-white hover:bg-green-600"
                    : label === "Pause"
                      ? "bg-yellow-500 text-white hover:bg-yellow-600"
                      : ""
              }`}
            >
              {t(label)}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  );
}
