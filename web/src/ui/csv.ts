// RFC 4180 CSV formatting and UTF-8 browser download helper with spreadsheet formula-injection neutralization.
export type CsvCell = string | number | boolean | null | undefined;

/**
 * Leading characters a spreadsheet may interpret as a formula (=, +, -, @, tab, CR), including when preceded by
 * whitespace (OWASP CSV injection defense).
 */
const FORMULA_START = /^(?:[\t\r]|[\s\u00A0]*[=+\-@])/;

/**
 * One CSV field (RFC 4180). Values come from devices or operators, so any value a spreadsheet would read as a formula
 * (=, +, -, @, tab, CR, or leading whitespace before =, +, -, @) gets a leading apostrophe.
 */
export function csvField(v: CsvCell): string {
  let s = v == null ? '' : String(v);
  if (FORMULA_START.test(s)) s = `'${s}`;
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

/** Formats headers and rows as RFC 4180 CSV with CRLF line endings and a trailing CRLF. */
export function toCsv(headers: readonly string[], rows: readonly (readonly CsvCell[])[]): string {
  return [headers, ...rows].map((r) => r.map(csvField).join(',')).join('\r\n') + '\r\n';
}

/** Triggers a UTF-8 (with BOM) CSV download and revokes the temporary object URL. */
export function downloadCsv(filename: string, csvText: string): void {
  const url = URL.createObjectURL(new Blob(['\uFEFF' + csvText], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  try {
    link.click();
  } finally {
    link.remove();
    // Defer revocation so Safari/WebKit finishes initiating the download before the blob URL disappears.
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
