/** spec172: the related BI reports of the source tables an answer was read from. */

/** The report id of a pasted report address (…?id=…), or the text itself when it is no address. */
export function reportIdFrom(text: string): string {
  const value = text.trim();
  if (!/^https?:\/\//i.test(value)) return value;
  return /[?&]id=([^&#\s]+)/.exec(value)?.[1] ?? value;
}

export function validReportId(id: string): boolean {
  return /^[A-Za-z0-9_-]{1,64}$/.test(id);
}

/** Where a report opens; none when no address is configured, so its name shows without a link. */
export function reportHref(prefix: string | undefined, id: string | undefined): string | undefined {
  if (!prefix || !/^https?:\/\//i.test(prefix) || !id || !validReportId(id)) return undefined;
  return prefix + encodeURIComponent(id);
}
