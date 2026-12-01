/**
 * Split a Telegram message timestamp (Unix seconds) into the date and time
 * strings shown in the file list's Date column.
 */
export function formatFileDate(
  unixSeconds: number,
  locale?: string,
): { date: string; time: string; full: string } {
  const value = new Date(unixSeconds * 1000);
  return {
    date: value.toLocaleDateString(locale),
    time: value.toLocaleTimeString(locale, {
      hour: "2-digit",
      minute: "2-digit",
    }),
    full: value.toLocaleString(locale),
  };
}
