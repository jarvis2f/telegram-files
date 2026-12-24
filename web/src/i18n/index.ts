import accounts from "./accounts.json";
import files from "./files.json";
import sharing from "./sharing.json";
import common from "./common.json";
import itAccounts from "./it/accounts.json";
import itFiles from "./it/files.json";
import itSharing from "./it/sharing.json";
import itCommon from "./it/common.json";

export const languages = { en: "English", it: "Italiano", "zh-CN": "简体中文" };
export type Locale = keyof typeof languages;
export type TranslationValues = Record<string, string | number>;
export type Translate = (message: string, values?: TranslationValues) => string;
export const LOCALE_STORAGE_KEY = "telegram-files-locale";

// 完整的英文原文同时用作默认译文，未识别的服务端消息保留原样。
export const chineseMessages: Record<string, string> = {
  ...accounts,
  ...files,
  ...sharing,
  ...common,
};

export const italianMessages: Record<string, string> = {
  ...itAccounts,
  ...itFiles,
  ...itSharing,
  ...itCommon,
};

const catalogs: Record<Locale, Record<string, string>> = {
  en: {},
  it: italianMessages,
  "zh-CN": chineseMessages,
};

export function isLocale(value: unknown): value is Locale {
  return typeof value === "string" && Object.hasOwn(languages, value);
}

export function translate(
  locale: Locale,
  message: string,
  values?: TranslationValues,
): string {
  const catalog = catalogs[locale];
  const template = Object.hasOwn(catalog, message) ? catalog[message]! : message;
  if (!values) return template;
  return template.replace(/\{(\w+)\}/g, (placeholder, key: string) =>
    Object.hasOwn(values, key) ? String(values[key]) : placeholder,
  );
}

export function formatLocalizedDate(
  locale: Locale,
  value: string | number | Date,
  options?: Intl.DateTimeFormatOptions,
): string {
  const date = value instanceof Date ? value : new Date(value);
  if (!Number.isFinite(date.getTime())) return "—";
  return new Intl.DateTimeFormat(locale, options).format(date);
}
