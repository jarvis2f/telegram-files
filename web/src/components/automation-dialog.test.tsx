import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { SWRConfig } from "swr";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import AutomationDialog from "@/components/automation-dialog";
import { type Auto } from "@/lib/types";

const mocks = vi.hoisted(() => ({
  account: "42",
  getChat: vi.fn(),
  post: vi.fn(),
  reload: vi.fn(),
  toast: vi.fn(),
}));

vi.mock("next/navigation", () => ({
  useSearchParams: () => new URLSearchParams({ id: mocks.account }),
}));
vi.mock("@/hooks/use-telegram-chat", () => ({
  useTelegramChat: () => mocks.getChat(),
}));
vi.mock("@/hooks/use-toast", () => ({
  useToast: () => ({ toast: mocks.toast }),
}));
vi.mock("@/hooks/use-is-mobile", () => ({ default: () => false }));
vi.mock("@/lib/api", () => ({ POST: mocks.post }));
vi.mock("@/components/automation-form", () => ({
  default: ({
    auto,
    onChange,
  }: {
    auto: Auto;
    onChange: (auto: Auto) => void;
  }) => (
    <input
      aria-label="Query keyword"
      value={auto.download.rule.query}
      onChange={(event) =>
        onChange({
          ...auto,
          download: {
            ...auto.download,
            rule: { ...auto.download.rule, query: event.target.value },
          },
        })
      }
    />
  ),
}));

function savedAuto(query = "saved") {
  return {
    state: 0,
    preload: { enabled: false },
    download: {
      enabled: true,
      rule: {
        query,
        fileTypes: ["video"],
        downloadHistory: false,
        downloadCommentFiles: false,
        filterExpr: "",
      },
    },
    transfer: {
      enabled: false,
      rule: {
        transferHistory: false,
        destination: "",
        transferPolicy: "GROUP_BY_CHAT",
        duplicationPolicy: "OVERWRITE",
        useCaptionName: false,
        extra: {},
      },
    },
  };
}

function setChat(
  id = "10",
  auto: ReturnType<typeof savedAuto> | undefined = savedAuto(),
) {
  mocks.getChat.mockReturnValue({
    isLoading: false,
    chat: { id, name: `Chat ${id}`, auto },
    reload: mocks.reload,
  });
}

function openDialog(edit = true) {
  const view = render(<AutomationDialog />, {
    wrapper: ({ children }) => (
      <SWRConfig value={{ provider: () => new Map() }}>{children}</SWRConfig>
    ),
  });
  fireEvent.click(screen.getByText(edit ? "Running" : "Stopped"));
  if (edit) fireEvent.click(screen.getByRole("button", { name: "Edit" }));
  return view;
}

describe("AutomationDialog drafts", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.account = "42";
    setChat();
    mocks.post.mockResolvedValue(undefined);
  });
  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  it("preserves edits when the same chat is revalidated", () => {
    const view = openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "my draft" },
    });

    setChat("10", savedAuto("server refresh"));
    view.rerender(<AutomationDialog />);

    expect(screen.getByLabelText("Query keyword")).toHaveValue("my draft");
  });

  it("also preserves the draft of a chat without saved automation", () => {
    mocks.getChat.mockReturnValue({
      isLoading: false,
      chat: { id: "10", name: "New chat" },
      reload: mocks.reload,
    });
    const view = openDialog(false);
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "first rule" },
    });

    mocks.getChat.mockReturnValue({
      isLoading: false,
      chat: { id: "10", name: "Refreshed chat" },
      reload: mocks.reload,
    });
    view.rerender(<AutomationDialog />);

    expect(screen.getByLabelText("Query keyword")).toHaveValue("first rule");
  });

  it("discards a cancelled draft when the dialog is reopened", () => {
    openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "cancelled" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    fireEvent.click(screen.getByText("Running"));
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));

    expect(screen.getByLabelText("Query keyword")).toHaveValue("saved");
  });

  it("does not carry an edited draft into another chat", async () => {
    const view = openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "first chat draft" },
    });
    setChat("20", savedAuto("second chat rule"));
    view.rerender(<AutomationDialog />);
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));

    expect(screen.getByLabelText("Query keyword")).toHaveValue(
      "second chat rule",
    );
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    await waitFor(() =>
      expect(mocks.post).toHaveBeenCalledWith(
        "/42/file/update-auto-settings?telegramId=42&chatId=20",
        expect.objectContaining({
          download: expect.objectContaining({
            rule: expect.objectContaining({ query: "second chat rule" }),
          }),
        }),
      ),
    );
  });

  it("resets the draft when the account changes but the chat ID is the same", () => {
    const view = openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "private draft" },
    });
    mocks.account = "55";
    setChat("10", savedAuto("other account"));
    view.rerender(<AutomationDialog />);
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    expect(screen.getByLabelText("Query keyword")).toHaveValue("other account");
    expect(mocks.post).not.toHaveBeenCalled();
  });

  it("still closes an unchanged dialog after a successful save", async () => {
    vi.useFakeTimers();
    openDialog();
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    });
    expect(screen.getByRole("button", { name: "Edit" })).toBeVisible();
    act(() => {
      vi.advanceTimersByTime(1100);
    });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("does not close a new edit when the previous save timer fires", async () => {
    vi.useFakeTimers();
    openDialog();
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    });
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "next draft" },
    });
    act(() => {
      vi.advanceTimersByTime(1100);
    });
    expect(screen.getByLabelText("Query keyword")).toHaveValue("next draft");
  });

  it("refreshes saved settings without discarding a newer draft", async () => {
    vi.useFakeTimers();
    let finish!: () => void;
    mocks.post.mockReturnValueOnce(
      new Promise<void>((resolve) => {
        finish = resolve;
      }),
    );
    const view = openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "submitted" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "still editing" },
    });
    await act(async () => finish());
    expect(mocks.reload).toHaveBeenCalledTimes(1);
    setChat("10", savedAuto("submitted"));
    view.rerender(<AutomationDialog />);
    act(() => {
      vi.advanceTimersByTime(1100);
    });
    expect(screen.getByLabelText("Query keyword")).toHaveValue("still editing");
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    fireEvent.click(screen.getByText("Running"));
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    expect(screen.getByLabelText("Query keyword")).toHaveValue("submitted");
  });

  it("reports a failed save and retains the editable draft", async () => {
    mocks.post.mockRejectedValue(new Error("fixture save failed"));
    openDialog();
    fireEvent.change(screen.getByLabelText("Query keyword"), {
      target: { value: "retry this draft" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));

    await waitFor(() =>
      expect(mocks.toast).toHaveBeenCalledWith(
        expect.objectContaining({
          variant: "error",
          title: "Failed to update auto settings",
          description: "fixture save failed",
        }),
      ),
    );
    expect(mocks.toast).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText("Query keyword")).toHaveValue(
      "retry this draft",
    );
    expect(mocks.reload).not.toHaveBeenCalled();
  });
});
