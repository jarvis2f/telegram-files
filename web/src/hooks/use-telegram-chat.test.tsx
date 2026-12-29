import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { TelegramChatProvider, useTelegramChat } from "./use-telegram-chat";

const mocks = vi.hoisted(() => ({
  search: "",
  push: vi.fn(),
  request: vi.fn(),
}));

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: mocks.push }),
  useSearchParams: () => new URLSearchParams(mocks.search),
}));
vi.mock("swr", () => ({
  default: (key: string) => {
    mocks.request(key);
    return { data: [], isLoading: false, mutate: vi.fn() };
  },
}));
vi.mock("@/hooks/use-toast", () => ({ useToast: () => ({ toast: vi.fn() }) }));

function Chat() {
  const { chat, handleSavedMessages, handleQueryChange } = useTelegramChat();
  return (
    <>
      <input
        aria-label="Search"
        onChange={(e) => handleQueryChange(e.target.value)}
      />
      <span>{chat?.name ?? "No chat"}</span>
      <button onClick={handleSavedMessages}>Saved</button>
    </>
  );
}

describe("Telegram chat navigation", () => {
  afterEach(() => {
    cleanup();
    mocks.search = "";
    mocks.push.mockReset();
    mocks.request.mockReset();
    vi.useRealTimers();
  });

  it("keeps punctuation in the search term and preserves the selected chat", () => {
    vi.useFakeTimers();
    mocks.search = "id=123&chatId=456";
    render(
      <TelegramChatProvider>
        <Chat />
      </TelegramChatProvider>,
    );
    const query = "Café R&D + C#";
    fireEvent.change(screen.getByLabelText("Search"), {
      target: { value: query },
    });
    act(() => {
      vi.advanceTimersByTime(500);
    });
    const url = new URL(mocks.request.mock.lastCall![0], "http://localhost");
    expect(url.searchParams.get("query")).toBe(query);
    expect(url.searchParams.get("archived")).toBe("false");
    expect(url.searchParams.get("chatId")).toBe("456");
  });

  it("navigates to the account's own chat even when it is absent from results", () => {
    mocks.search = "id=123&chatId=456";
    render(
      <TelegramChatProvider>
        <Chat />
      </TelegramChatProvider>,
    );
    fireEvent.click(screen.getByRole("button", { name: "Saved" }));
    expect(mocks.push).toHaveBeenCalledWith("/accounts?id=123&chatId=123");
  });

  it("identifies the selected saved chat while chat results are unavailable", () => {
    mocks.search = "id=123&chatId=123";
    render(
      <TelegramChatProvider>
        <Chat />
      </TelegramChatProvider>,
    );
    expect(screen.getByText("Saved Messages")).toBeVisible();
    fireEvent.click(screen.getByRole("button", { name: "Saved" }));
    expect(mocks.push).not.toHaveBeenCalled();
  });
});
