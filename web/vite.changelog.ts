// The What's new notes as a Vite plugin (vite.config.ts): CHANGELOG.md, read at build time.
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { Plugin } from 'vite';
import {
  HIGHLIGHT_ICONS,
  RELEASE_VERSION,
  releaseSection,
  releaseVersions,
  unreleasedSection,
  type ChangelogSection,
  type Highlight,
  type HighlightIcon,
  type ParsedSection,
} from './src/whatsnew/changelog.ts';
import { parseNotes } from './src/whatsnew/markdown.ts';

/**
 * The What's new dialog's notes: the repository's CHANGELOG.md, read at build time (docker/web.Dockerfile copies it
 * next to web/). `virtual:mdmesh-changelog` holds the versions with a section, and loads the sections themselves as
 * a chunk of their own (`virtual:mdmesh-changelog/notes`), cut by release/changelog-section.sh's rules
 * (src/whatsnew/changelog.ts) and read into blocks (src/whatsnew/markdown.ts). Unreleased is in dev builds only
 * (`vite`, and tests): the fragments in changes/, next to CHANGELOG.md, as the release would render them (a new
 * fragment shows after a restart). Types: virtual.d.ts.
 * A production build fails without CHANGELOG.md; a dev server or test run only warns. A release's highlights come from
 * `highlights` (readHighlights), their images bundled beside the notes. `file` and `highlights` are for tests.
 */
export function changelogNotes(
  appVersion: string | undefined,
  file = fileURLToPath(new URL('../CHANGELOG.md', import.meta.url)),
  highlights = join(dirname(fileURLToPath(import.meta.url)), 'whatsnew'),
): Plugin {
  const INDEX = 'virtual:mdmesh-changelog';
  const NOTES = 'virtual:mdmesh-changelog/notes';
  let dev = true;
  return {
    name: 'mdmesh-changelog',
    configResolved(config) {
      dev = !config.isProduction;
    },
    resolveId(id) {
      return id === INDEX || id === NOTES ? `\0${id}` : null;
    },
    load(id) {
      if (id !== `\0${INDEX}` && id !== `\0${NOTES}`) return null;
      let text = '';
      if (existsSync(file)) {
        this.addWatchFile(file);
        text = readFileSync(file, 'utf8');
      } else if (!dev) {
        // A release image without its notes would show What's new to no one, silently: refuse to build it.
        this.error(`${file} not found: a production build needs it for What's new (docker/web.Dockerfile copies it next to web/)`);
      } else {
        this.warn(`${file} not found: the console runs without What's new notes`);
      }
      const versions = releaseVersions(text);
      const unreleased = dev ? unreleasedSection(fragments(join(dirname(file), 'changes'), (f) => this.addWatchFile(f))) : null;
      if (id === `\0${INDEX}`) {
        const v = appVersion?.replace(/^v/, '');
        if (!dev && v && RELEASE_VERSION.test(v) && !versions.includes(v)) {
          this.warn(`CHANGELOG.md has no section for VITE_APP_VERSION ${v}: What's new shows nothing for it`);
        }
        return [
          `export const versions = ${JSON.stringify(versions)};`,
          `export const hasUnreleased = ${unreleased !== null};`,
          `export const load = () => import(${JSON.stringify(NOTES)});`,
        ].join('\n');
      }
      const warn = (m: string) => this.warn(m);
      const watch = (f: string) => this.addWatchFile(f);
      if (existsSync(highlights)) {
        for (const v of readdirSync(highlights)) {
          if (RELEASE_VERSION.test(v) && !versions.includes(v)) warn(`${join(highlights, v)}: CHANGELOG.md has no ${v}, so its highlights are left out`);
        }
      }
      // Each image is imported, so the build hashes it and its URL sits in this chunk.
      const images: string[] = [];
      const sections = versions.map((v) => {
        const section = JSON.stringify(read(releaseSection(text, v)!));
        const list = readHighlights(highlights, v, warn, watch).map(({ image, ...h }) => {
          if (!image) return JSON.stringify(h);
          images.push(`import image${images.length} from ${JSON.stringify(`${image}?url`)};`);
          return `{ ...${JSON.stringify(h)}, image: image${images.length - 1} }`;
        });
        return `${JSON.stringify(v)}: ${list.length ? `{ ...${section}, highlights: [${list.join(', ')}] }` : section}`;
      });
      return [
        ...images,
        `export const sections = {${sections.join(', ')}};`,
        `export const unreleased = ${JSON.stringify(unreleased && read(unreleased))};`,
      ].join('\n');
    },
  };
}

/** A section read into blocks here, at build time: the console carries the blocks, not the Markdown reader. */
const read = (s: ChangelogSection): ParsedSection => ({ version: s.version, date: s.date, notes: parseNotes(s.body) });

/** The largest image a highlight may carry, in bytes. */
export const HIGHLIGHT_IMAGE_MAX = 300 * 1024;
const IMAGE = /^[\w.-]+\.(png|jpe?g|webp|avif)$/i;

/**
 * A release's highlights, from `<dir>/<version>/highlights.json` if it has one: a JSON list of `{ title, text, icon,
 * image }`, icon and image optional, image a file beside highlights.json (changes/README.md). Anything wrong in the
 * file leaves the release without highlights, with a warning: the build goes on, and What's new shows the notes alone.
 * `image` here is the file's path.
 */
export function readHighlights(dir: string, version: string, warn: (message: string) => void, watch: (file: string) => void): Highlight[] {
  const file = join(dir, version, 'highlights.json');
  if (!existsSync(file)) return [];
  watch(file);
  const fail = (why: string): Highlight[] => {
    warn(`${file}: ${why}. What's new shows ${version} without highlights`);
    return [];
  };
  let data: unknown;
  try {
    data = JSON.parse(readFileSync(file, 'utf8'));
  } catch (e) {
    return fail(`not JSON (${(e as Error).message})`);
  }
  if (!Array.isArray(data) || data.length === 0) return fail('not a list of highlights');
  const out: Highlight[] = [];
  for (const [i, h] of data.entries()) {
    const at = `highlight ${i + 1}`;
    if (!h || typeof h !== 'object' || Array.isArray(h)) return fail(`${at} is not an object`);
    const { title, text, icon, image, ...rest } = h as Record<string, unknown>;
    if (Object.keys(rest).length) return fail(`${at} has fields it doesn't know: ${Object.keys(rest).join(', ')}`);
    if (typeof title !== 'string' || !title.trim()) return fail(`${at} has no title`);
    if (typeof text !== 'string' || !text.trim()) return fail(`${at} has no text`);
    if (icon !== undefined && !HIGHLIGHT_ICONS.includes(icon as HighlightIcon)) return fail(`${at}: icon is one of ${HIGHLIGHT_ICONS.join(', ')}`);
    let path: string | undefined;
    if (image !== undefined) {
      if (typeof image !== 'string' || !IMAGE.test(image) || basename(image) !== image) {
        return fail(`${at}: image is the name of a .png, .jpg, .webp or .avif file beside highlights.json`);
      }
      path = join(dir, version, image);
      if (!existsSync(path)) return fail(`${at}: ${image} not found`);
      const size = statSync(path).size;
      if (size > HIGHLIGHT_IMAGE_MAX) return fail(`${at}: ${image} is ${Math.ceil(size / 1024)} KB, over the ${HIGHLIGHT_IMAGE_MAX / 1024} KB limit`);
      watch(path);
    }
    out.push({ title: title.trim(), text: text.trim(), ...(icon ? { icon: icon as HighlightIcon } : {}), ...(path ? { image: path } : {}) });
  }
  return out;
}

/** The fragments in `dir` (changes/), each file watched; none when it isn't there. */
function fragments(dir: string, watch: (file: string) => void): { name: string; text: string }[] {
  if (!existsSync(dir)) return [];
  return readdirSync(dir)
    .filter((name) => name.endsWith('.md') && name !== 'README.md')
    .map((name) => {
      watch(join(dir, name));
      return { name, text: readFileSync(join(dir, name), 'utf8') };
    });
}
