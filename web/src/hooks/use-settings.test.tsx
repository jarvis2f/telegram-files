import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { request } from "@/lib/api";
import { toast } from "@/hooks/use-toast";
import { SettingsProvider, useSettings } from "@/hooks/use-settings";

vi.mock("swr", () => ({
  default: () => ({
    data: {},
    isLoading: false,
    mutate: vi.fn().mockResolvedValue(undefined),
  }),
}));

vi.mock("@/lib/api", () => ({
  request: vi.fn(),
}));

vi.mock("@/hooks/use-toast", () => ({
  toast: vi.fn(),
}));

vi.mock("@/hooks/use-i18n", () => ({
  useI18n: () => ({
    t: (message: string) =>
      message === "Settings updated" ? "设置已保存" : message,
  }),
}));

const requestMock = vi.mocked(request);
const toastMock = vi.mocked(toast);

function SaveSettings() {
  const { updateSettings } = useSettings();
  return (
    <button type="button" onClick={() => void updateSettings({})}>
      save
    </button>
  );
}

describe("SettingsProvider", () => {
  afterEach(() => {
    cleanup();
    requestMock.mockReset();
    toastMock.mockReset();
  });

  it("uses the active locale for the save confirmation", async () => {
    requestMock.mockResolvedValue({});

    render(
      <SettingsProvider>
        <SaveSettings />
      </SettingsProvider>,
    );
    fireEvent.click(screen.getByRole("button", { name: "save" }));

    await waitFor(() =>
      expect(toastMock).toHaveBeenCalledWith({
        variant: "success",
        description: "设置已保存",
      }),
    );
  });
});
