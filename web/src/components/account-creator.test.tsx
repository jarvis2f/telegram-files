import { act, cleanup, render } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import AccountCreator from "@/components/account-creator";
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
    translate: (message: string) => message,
  },
}));

vi.mock("@/hooks/use-toast", () => ({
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

vi.mock("@/hooks/use-i18n", () => ({
  useI18n: () => ({ t: mocks.state.translate }),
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

describe("AccountCreator authorization events", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    mocks.state.lastJsonMessage = {
      type: WebSocketMessageType.AUTHORIZATION,
      data: { constructor: TelegramConstructor.STATE_READY },
    };
    mocks.state.translate = (message) => message;
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  it("does not replay the ready event when the locale changes", () => {
    const onLoginSuccess = vi.fn();
    const { rerender } = render(
      <AccountCreator isAdd proxyName="" onLoginSuccess={onLoginSuccess} />,
    );

    expect(mocks.toast).toHaveBeenCalledTimes(1);

    mocks.state.translate = (message) => `ZH:${message}`;
    rerender(
      <AccountCreator isAdd proxyName="" onLoginSuccess={onLoginSuccess} />,
    );

    expect(mocks.toast).toHaveBeenCalledTimes(1);
    act(() => {
      vi.advanceTimersByTime(1100);
    });
    expect(mocks.mutate).toHaveBeenCalledTimes(1);
    expect(onLoginSuccess).toHaveBeenCalledTimes(1);
  });
});
