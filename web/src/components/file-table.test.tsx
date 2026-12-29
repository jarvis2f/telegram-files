import { LocalStorageProvider } from "@/hooks/use-local-storage";
import { TooltipProvider } from "@/components/ui/tooltip";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { FileTable } from "@/components/file-table";

const results = vi.hoisted(() => ({
  files: [] as { id: number }[],
  filters: { type: "media" },
  handleLoadMore: vi.fn(),
}));

vi.mock("@/hooks/use-files", () => ({ useFiles: () => results }));
vi.mock("@/components/file-filters", () => ({ default: () => null }));
vi.mock("@/components/file-viewer", () => ({ default: () => null }));
vi.mock("@/components/file-row", () => ({ default: () => null }));

afterEach(() => {
  cleanup();
  results.files = [];
});

it("disables select all for empty results, including after filtering", () => {
  const table = () => (
    <LocalStorageProvider>
      <TooltipProvider>
        <FileTable accountId="-1" chatId="-1" />
      </TooltipProvider>
    </LocalStorageProvider>
  );
  const { rerender } = render(table());
  const all = screen.getByRole("checkbox", { name: "Select all files" });
  expect(all).not.toBeChecked();
  expect(all).toBeDisabled();

  results.files = [{ id: 1 }, { id: 2 }];
  rerender(table());
  expect(all).toBeEnabled();
  fireEvent.click(all);
  expect(all).toBeChecked();

  expect(screen.getByText("2 files selected")).toBeVisible();

  results.files = [{ id: 2 }, { id: 3 }];
  rerender(table());
  expect(all).not.toBeChecked();
  expect(screen.getByText("1 file selected")).toBeVisible();

  results.files = [{ id: 3 }, { id: 4 }];
  rerender(table());
  expect(all).not.toBeChecked();
  expect(screen.queryByText(/files? selected/)).not.toBeInTheDocument();
  fireEvent.click(all);
  expect(all).toBeChecked();
  fireEvent.click(all);
  expect(all).not.toBeChecked();

  results.files = [];
  rerender(table());
  expect(all).toBeDisabled();
  expect(all).not.toBeChecked();
});
