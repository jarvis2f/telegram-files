import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { Calendar } from "@/components/ui/calendar";
import { LanguageSwitcher } from "@/components/language-switcher";
import { I18nProvider, useI18n } from "@/hooks/use-i18n";
import {
  chineseMessages,
  italianMessages,
  LOCALE_STORAGE_KEY,
  translate,
} from "@/i18n";

function Example() {
  const { t, formatDate } = useI18n();
  return (
    <>
      <LanguageSwitcher />
      <p>{t("Files")}</p>
      <p>
        {formatDate("2025-11-19T12:00:00Z", {
          dateStyle: "long",
          timeZone: "UTC",
        })}
      </p>
    </>
  );
}

function renderExample() {
  return render(
    <I18nProvider>
      <Example />
    </I18nProvider>,
  );
}

beforeEach(() => {
  const entries = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (key: string) => entries.get(key) ?? null,
    setItem: (key: string, value: string) => entries.set(key, value),
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  document.documentElement.lang = "en";
});

function selectLanguage(triggerName: string, optionName: string) {
  fireEvent.keyDown(screen.getByRole("button", { name: triggerName }), {
    key: "Enter",
  });
  fireEvent.click(screen.getByRole("menuitem", { name: optionName }));
}

describe("interface language", () => {
  it("persists Italian and formats dates in Italian", () => {
    const view = renderExample();
    selectLanguage("Language", "Italiano");
    view.unmount();
    renderExample();
    expect(screen.getByRole("button", { name: "Lingua" })).toHaveAttribute(
      "title",
      "Italiano",
    );
    expect(document.documentElement.lang).toBe("it");
    expect(screen.getByText("19 novembre 2025")).toBeVisible();
    expect(translate("it", "Unknown {name}", { name: "Files" })).toBe(
      "Unknown Files",
    );
  });

  it("uses Italian numbers, date-fns and calendar navigation", () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, "it");
    function Formats() {
      const { formatNumber, dateLocale } = useI18n();
      return (
        <>
          <p>{formatNumber(12345.6)}</p>
          <p>{dateLocale.localize.month(10)}</p>
          <Calendar defaultMonth={new Date(2025, 10, 1)} />
        </>
      );
    }
    render(
      <I18nProvider>
        <Formats />
      </I18nProvider>,
    );
    expect(screen.getByText("12.345,6")).toBeVisible();
    expect(screen.getByText("novembre")).toBeVisible();
    fireEvent.click(
      screen.getByRole("button", { name: "Vai al mese successivo" }),
    );
    expect(screen.getByText("dicembre 2025")).toBeVisible();
  });

  it("defaults to English and restores the selected language on a fresh render", () => {
    const { unmount } = renderExample();
    expect(screen.getByText("Files")).toBeVisible();
    expect(screen.getByText("November 19, 2025")).toBeVisible();
    expect(document.documentElement.lang).toBe("en");

    selectLanguage("Language", "简体中文");
    expect(screen.getByText("文件")).toBeVisible();
    expect(screen.getByText("2025年11月19日")).toBeVisible();
    expect(document.documentElement.lang).toBe("zh-CN");
    expect(window.localStorage.getItem(LOCALE_STORAGE_KEY)).toBe("zh-CN");

    unmount();
    renderExample();
    expect(screen.getByRole("button", { name: "语言" })).toHaveAttribute(
      "title",
      "简体中文",
    );
    expect(screen.getByText("文件")).toBeVisible();

    selectLanguage("语言", "English");
    expect(screen.getByText("Files")).toBeVisible();
    expect(document.documentElement.lang).toBe("en");
  });

  it("ignores an unsupported stored locale and works without writable storage", () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, "unsupported");
    renderExample();
    expect(screen.getByText("Files")).toBeVisible();
    vi.spyOn(window.localStorage, "setItem").mockImplementation(() => {
      throw new DOMException("Storage is unavailable");
    });
    selectLanguage("Language", "简体中文");
    expect(screen.getByText("文件")).toBeVisible();
  });

  it("takes language changes from another tab into account", () => {
    renderExample();
    fireEvent(
      window,
      new StorageEvent("storage", {
        key: LOCALE_STORAGE_KEY,
        newValue: "zh-CN",
      }),
    );
    expect(screen.getByText("文件")).toBeVisible();
  });
});

describe("translation catalog", () => {
  it("interpolates values without replacing unknown messages or user text", () => {
    expect(translate("en", "Delete {tag}", { tag: "{tag}" })).toBe(
      "Delete {tag}",
    );
    expect(translate("zh-CN", "Delete {tag}", { tag: "example" })).toBe(
      "删除标签“example”",
    );
    expect(translate("zh-CN", "Unrecognized API message")).toBe(
      "Unrecognized API message",
    );
    expect(translate("zh-CN", "constructor")).toBe("constructor");
  });

  it("covers the shared message catalog in Italian", () => {
    expect(Object.keys(italianMessages).sort()).toEqual(
      Object.keys(chineseMessages).sort(),
    );
  });

  it.each([chineseMessages, italianMessages])(
    "keeps named placeholders in every translated template",
    (catalog) => {
      const placeholders = (text: string) =>
        [...new Set(text.match(/\{\w+\}/g) ?? [])].sort();
      for (const [source, translated] of Object.entries(catalog)) {
        expect(translated.trim(), source).not.toBe("");
        expect(placeholders(translated), source).toEqual(placeholders(source));
      }
    },
  );
});
