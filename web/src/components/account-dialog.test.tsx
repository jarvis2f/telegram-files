import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { AccountDialog } from "@/components/account-dialog";
import { I18nProvider } from "@/hooks/use-i18n";
import { LOCALE_STORAGE_KEY } from "@/i18n";
import {
  TelegramConstructor,
  WebSocketMessageType,
} from "@/lib/websocket-types";

const mocks = vi.hoisted(() => ({
  toast: vi.fn(),
  mutate: vi.fn(),
  resetAccount: vi.fn(),
  triggerMethod: vi.fn(),
  triggerCreate: vi.fn(),
  state: {
    lastJsonMessage: null as unknown,
  },
}));

vi.mock("@/hooks/use-toast", () => ({
  toast: mocks.toast,
  useToast: () => ({ toast: mocks.toast }),
}));

vi.mock("@/hooks/use-websocket", () => ({
  useWebsocket: () => ({ lastJsonMessage: mocks.state.lastJsonMessage }),
}));

vi.mock("@/hooks/use-telegram-account", () => ({
  useTelegramAccount: () => ({
    account: undefined,
    resetAccount: mocks.resetAccount,
  }),
}));

vi.mock("@/hooks/use-telegram-method", () => ({
  useTelegramMethod: () => ({
    triggerMethod: mocks.triggerMethod,
    isMethodExecuting: false,
  }),
}));

vi.mock("@/components/proxys-dialog", () => ({
  default: () => null,
}));

vi.mock("swr", () => ({
  useSWRConfig: () => ({ mutate: mocks.mutate }),
}));

vi.mock("swr/mutation", () => ({
  default: () => ({
    trigger: mocks.triggerCreate,
    isMutating: false,
    error: undefined,
  }),
}));

vi.mock("use-debounce", () => ({
  useDebounce: (value: unknown) => [value],
}));

vi.mock("lottie-react", () => ({
  default: () => null,
}));

describe("AccountDialog authorization events", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    mocks.state.lastJsonMessage = null;
  });

  afterEach(() => {
    cleanup();
    document.documentElement.lang = "";
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  it("handles a ready event once when another tab changes the language", () => {
    function TestDialog() {
      return (
        <I18nProvider>
          <AccountDialog isAdd>
            <button type="button">Open account dialog</button>
          </AccountDialog>
        </I18nProvider>
      );
    }

    const { rerender } = render(<TestDialog />);
    fireEvent.click(
      screen.getByRole("button", { name: "Open account dialog" }),
    );

    mocks.state.lastJsonMessage = {
      type: WebSocketMessageType.AUTHORIZATION,
      data: { constructor: TelegramConstructor.STATE_READY },
    };
    rerender(<TestDialog />);
    expect(mocks.toast).toHaveBeenCalledTimes(1);

    act(() => {
      window.dispatchEvent(
        new StorageEvent("storage", {
          key: LOCALE_STORAGE_KEY,
          newValue: "zh-CN",
        }),
      );
    });
    expect(document.documentElement.lang).toBe("zh-CN");
    expect(mocks.toast).toHaveBeenCalledTimes(1);

    act(() => {
      vi.advanceTimersByTime(1000);
    });
    expect(mocks.mutate).toHaveBeenCalledTimes(1);
    expect(mocks.mutate).toHaveBeenCalledWith("/telegrams");
    expect(screen.queryByRole("dialog")).toBeNull();
  });
});
