import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { useBatchUpdateTags } from "@/components/file-tags";
import { type TelegramFile } from "@/lib/types";

const mocks = vi.hoisted(() => ({ post: vi.fn() }));

vi.mock("@/lib/api", () => ({ POST: mocks.post }));

afterEach(cleanup);

describe("useBatchUpdateTags", () => {
  it("restores the saved tags when every file fails", async () => {
    mocks.post.mockRejectedValue(new Error("Telegram account not found!"));
    const onTagsUpdate = vi.fn();
    const files = [{ uniqueId: "file-1", tags: "saved" }] as TelegramFile[];
    const { result } = renderHook(() =>
      useBatchUpdateTags({ files, onTagsUpdate }),
    );

    act(() => result.current.setTags(["saved", "new"]));
    await act(() => result.current.toggleUpdateTags(["saved", "new"]));

    expect(result.current.tags).toEqual(["saved"]);
    expect(onTagsUpdate).not.toHaveBeenCalled();
  });
});
