// The notes vite.changelog.ts (the changelogNotes plugin vite.config.ts uses) bundles from CHANGELOG.md.

declare module 'virtual:mdmesh-changelog' {
  /** The versions (X.Y.Z) whose CHANGELOG.md section this build carries, newest first. */
  export const versions: readonly string[];
  /** A dev build with fragments in changes/ (the next release's notes). */
  export const hasUnreleased: boolean;
  /** The sections themselves, a chunk of their own. */
  export function load(): Promise<typeof import('virtual:mdmesh-changelog/notes')>;
}

declare module 'virtual:mdmesh-changelog/notes' {
  /** Each section read at build time (markdown.ts parseNotes). */
  export const sections: Readonly<Record<string, import('./changelog').ParsedSection>>;
  /** Dev builds only. */
  export const unreleased: import('./changelog').ParsedSection | null;
}
