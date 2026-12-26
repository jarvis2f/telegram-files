"use client";

import React from "react";
import prettyBytes from "pretty-bytes";
import { type TelegramFile } from "@/lib/types";
import FilePreview from "@/components/file-image";
import FileStatus from "@/components/file-status";
import FileControl from "@/components/file-control";
import { Progress } from "@/components/ui/progress";
import { Checkbox } from "@/components/ui/checkbox";
import { Badge } from "@/components/ui/badge";
import { cn } from "@/lib/utils";
import { useI18n } from "@/hooks/use-i18n";

interface FileGalleryProps {
  files: TelegramFile[];
  selectedFiles: Set<number>;
  onSelectFile: (fileId: number, shiftKey: boolean) => void;
  onFileClick: (file: TelegramFile) => void;
}

export function FileGallery({
  files,
  selectedFiles,
  onSelectFile,
  onFileClick,
}: FileGalleryProps) {
  const { t } = useI18n();

  return (
    <div className="grid grid-cols-2 gap-3 p-3 sm:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5 2xl:grid-cols-6">
      {files.map((file, index) => {
        const isSelected = selectedFiles.has(file.id);
        const progress =
          file.size > 0
            ? Math.min(100, Math.round((file.downloadedSize / file.size) * 100))
            : 0;
        const showProgress =
          file.downloadStatus === "downloading" ||
          file.downloadStatus === "paused";
        const displayName =
          file.fileName || file.caption || t(file.type || "file");

        return (
          <div
            key={`${file.messageId}-${file.uniqueId}-${index}`}
            className={cn(
              "group relative flex flex-col overflow-hidden rounded-lg border bg-card transition-all hover:border-primary/40 hover:shadow-sm",
              isSelected && "border-primary ring-2 ring-primary/25",
            )}
          >
            {/* Preview Area */}
            <div
              role="button"
              tabIndex={0}
              onClick={() => onFileClick(file)}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  onFileClick(file);
                }
              }}
              className="relative aspect-[4/3] w-full cursor-pointer overflow-hidden bg-muted/50"
            >
              <FilePreview
                file={file}
                isGalleryLayout={true}
                className="h-full w-full rounded-none object-cover transition-transform duration-200 group-hover:scale-[1.03]"
              />

              {/* Top-left selection checkbox */}
              <div
                onClick={(e) => e.stopPropagation()}
                className={cn(
                  "absolute left-2 top-2 z-10 flex h-6 w-6 items-center justify-center rounded-md bg-background/85 backdrop-blur-sm transition-opacity",
                  isSelected
                    ? "opacity-100"
                    : "opacity-0 group-hover:opacity-100",
                )}
              >
                <Checkbox
                  checked={isSelected}
                  aria-label={displayName}
                  onClick={(e) => {
                    onSelectFile(file.id, e.shiftKey);
                  }}
                />
              </div>

              {/* Top-right type badge */}
              <Badge
                variant="secondary"
                className="pointer-events-none absolute right-2 top-2 bg-background/80 px-1.5 py-0 text-[10px] font-medium uppercase tracking-wide backdrop-blur-sm"
              >
                {t(file.type)}
              </Badge>

              {/* Progress strip along bottom of preview */}
              {showProgress && (
                <div className="absolute inset-x-0 bottom-0 p-1.5">
                  <Progress
                    value={progress}
                    variant="download"
                    data-download-state={file.downloadStatus}
                  />
                </div>
              )}
            </div>

            {/* Metadata & Controls */}
            <div className="flex flex-1 flex-col gap-2 p-2.5">
              <div className="min-w-0">
                <p
                  className="truncate text-xs font-medium text-foreground"
                  title={displayName}
                >
                  {displayName}
                </p>
                <p className="mt-0.5 text-[11px] text-muted-foreground tabular-nums">
                  {prettyBytes(file.size ?? 0)}
                </p>
              </div>

              <div className="mt-auto flex items-center justify-between gap-1 pt-1">
                <FileStatus file={file} className="justify-start" />
                <div
                  onClick={(e) => e.stopPropagation()}
                  className="shrink-0"
                >
                  <FileControl file={file} />
                </div>
              </div>
            </div>
          </div>
        );
      })}
    </div>
  );
}
