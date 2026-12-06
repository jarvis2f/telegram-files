import { describe, expect, it } from "vitest";
import { formatFileDate } from "@/lib/file-date";

describe("formatFileDate", () => {
  it("converts Unix seconds, not milliseconds", () => {
    const { date } = formatFileDate(1_700_000_000, "en-US");
    expect(date).toMatch(/2023/);
  });

  it("returns separate date and time parts plus the full timestamp", () => {
    const { date, time, full } = formatFileDate(1_700_000_000, "en-US");
    expect(full).toContain(date);
    expect(time).toMatch(/\d{2}:\d{2}/);
  });

  it("uses the selected Chinese locale for both the cell and tooltip", () => {
    const { date, time, full } = formatFileDate(1_700_000_000, "zh-CN");
    expect(date).toMatch(/^2023\/11\/\d{1,2}$/);
    expect(time).toMatch(/^\d{2}:\d{2}$/);
    expect(full).toContain(date);
  });
});
