import type { ReactNode } from 'react';

/** Text with no spaces (a package name, an address) that may wrap after any of `marks`, so one long run neither widens
 * its box nor breaks mid-word. Each break is a <wbr>, which adds nothing to the text or to what is copied. */
export function breakAfter(text: string, marks: string): ReactNode[] {
  const parts: ReactNode[] = [];
  let start = 0;
  for (let i = 0; i < text.length - 1; i++) {
    if (!marks.includes(text[i])) continue;
    parts.push(text.slice(start, i + 1), <wbr key={i} />);
    start = i + 1;
  }
  parts.push(text.slice(start));
  return parts;
}
