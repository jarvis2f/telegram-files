import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import FileBatchControl from "@/components/file-batch-control";
import { type TelegramFile } from "@/lib/types";

const mocks = vi.hoisted(() => ({ post: vi.fn(), toast: vi.fn() }));

vi.mock("@/hooks/use-toast", () => ({ toast: mocks.toast }));
vi.mock("@/hooks/use-settings", () => ({
  useSettings: () => ({ settings: { tags: "new" } }),
}));
vi.mock("@/lib/api", () => ({ POST: mocks.post }));

const files = [1, 2, 3].map((id) => ({
  id,
  telegramId: 42,
  chatId: 100,
  messageId: id,
  uniqueId: `file-${id}`,
  downloadStatus: "idle",
  loaded: true,
})) as TelegramFile[];

const partialResult = {
  succeeded: 1,
  failed: [{ uniqueId: "file-2", error: "File not found" }],
};

const partialToast = expect.objectContaining({
  description: "1 files processed, 1 failed: File not found",
  variant: "warning",
}) as unknown;

function renderSelection() {
  const setSelectedFiles = vi.fn();
  const updateField = vi.fn().mockResolvedValue(undefined);
  render(
    <FileBatchControl
      selectedFiles={new Set([1, 2])}
      setSelectedFiles={setSelectedFiles}
      files={files}
      updateField={updateField}
    />,
  );
  return { setSelectedFiles, updateField };
}

function selectTag() {
  fireEvent.click(screen.getByRole("button", { name: /Edit Tags/ }));
  fireEvent.click(screen.getByRole("button", { name: "new" }));
}

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe("FileBatchControl", () => {
  it("keeps only the failed files selected", async () => {
    mocks.post.mockResolvedValue(partialResult);
    const { setSelectedFiles } = renderSelection();

    fireEvent.click(screen.getByRole("button", { name: /Download/ }));

    await waitFor(() => expect(mocks.toast).toHaveBeenCalledWith(partialToast));
    expect(setSelectedFiles).toHaveBeenCalledExactlyOnceWith(new Set([2]));
  });

  it("clears the selection when every file is processed", async () => {
    mocks.post.mockResolvedValue({ succeeded: 2, failed: [] });
    const { setSelectedFiles } = renderSelection();

    fireEvent.click(screen.getByRole("button", { name: /Download/ }));

    await waitFor(() =>
      expect(setSelectedFiles).toHaveBeenCalledExactlyOnceWith(new Set()),
    );
  });

  it("keeps the selection when every file fails", async () => {
    mocks.post.mockRejectedValue(new Error("Telegram account not found!"));
    const { setSelectedFiles } = renderSelection();

    fireEvent.click(screen.getByRole("button", { name: /Download/ }));

    await waitFor(() =>
      expect(screen.getByRole("button", { name: /Download/ })).toBeEnabled(),
    );
    expect(mocks.post).toHaveBeenCalledOnce();
    expect(setSelectedFiles).not.toHaveBeenCalled();
  });

  it("updates the tags of the processed files and keeps the others selected", async () => {
    mocks.post.mockResolvedValue(partialResult);
    const { setSelectedFiles, updateField } = renderSelection();

    selectTag();

    await waitFor(() => expect(mocks.toast).toHaveBeenCalledWith(partialToast));
    expect(updateField).toHaveBeenCalledExactlyOnceWith("file-1", {
      tags: "new",
    });
    expect(setSelectedFiles).toHaveBeenCalledExactlyOnceWith(new Set([2]));
  });

  it("does not update any tag when every file fails", async () => {
    mocks.post.mockRejectedValue(new Error("Telegram account not found!"));
    const { setSelectedFiles, updateField } = renderSelection();

    selectTag();

    await waitFor(() => expect(mocks.post).toHaveBeenCalledOnce());
    expect(updateField).not.toHaveBeenCalled();
    expect(setSelectedFiles).not.toHaveBeenCalled();
  });
});
