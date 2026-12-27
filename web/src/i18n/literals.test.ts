// @vitest-environment node
// The literals ratchet: English written straight into the UI, counted per file with the TypeScript API, may only go
// down. New text goes through react-intl (`defineMessages`, `<FormattedMessage>`, `intl.formatMessage`, with an
// explicit id; see web/README.md), so it can be translated; the text that was there before 0.6.0 is grandfathered
// in literals-baseline.json and lowered as areas move to messages. It is a count per file: turning one string into a
// message pays for one new raw string in the same file, which review sees in the diff.
//
// What counts as a literal (each string once):
// - JSX text with a letter in it (`<p>No devices</p>`), except inside <code> and <kbd> and the brand name;
// - a string or template shown as a JSX child (`<b>{on ? 'Enabled' : 'Disabled'}</b>`, `<b>{'Save'}</b>`), or given
//   to a UI attribute or property (`title`, `label`, `header`, `children`, `placeholder`, `aria-label`, `help`,
//   anything ending in Label, Text, Title…), through ( ), ?: arms, ??, || and &&;
// - anywhere else, a capitalised sentence: `'Couldn’t save the device.'`, `` `Wipe ${n} devices?` ``.
// Not counted: tests and test helpers, the dev-only component gallery, the contrast test data, fork extensions
// (src/extensions/), module specifiers, types, a message descriptor's own id/defaultMessage/description, and text for
// developers: console.* arguments, `new …Error(…)` messages, and the operands of ===, !==, ==, != and `case`.
//
// A file above its baseline fails, listing its literals with their lines. A file below it fails too, until the
// baseline is lowered with `npm run i18n:baseline`, which only ever lowers counts. Code moved to another file moves its
// count by hand.
//
// The API runs TypeScript's native compiler (tsgo, the binary `tsc` is) over IPC. `typescript` is pinned exactly
// (package.json) and updated on its own (.github/dependabot.yml), because `typescript/unstable/*` may change in any
// release. Each closed session prints "context canceled" on stderr: that is tsgo shutting down, not an error.
import { readFileSync, writeFileSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { SyntaxKind, type Node, type SourceFile } from 'typescript/unstable/ast';
import {
  isBinaryExpression,
  isCallExpression,
  isCaseClause,
  isConditionalExpression,
  isIdentifier,
  isJsxAttribute,
  isJsxAttributes,
  isJsxElement,
  isJsxExpression,
  isJsxFragment,
  isJsxOpeningElement,
  isJsxSelfClosingElement,
  isNewExpression,
  isNoSubstitutionTemplateLiteral,
  isObjectLiteralExpression,
  isParenthesizedExpression,
  isPropertyAccessExpression,
  isPropertyAssignment,
  isStringLiteral,
  isTemplateExpression,
} from 'typescript/unstable/ast/is';
import { createVirtualFileSystem } from 'typescript/unstable/fs';
import { API } from 'typescript/unstable/sync';
import { describe, expect, it } from 'vitest';

const WEB = resolve(import.meta.dirname, '../..');
const BASELINE = join(import.meta.dirname, 'literals-baseline.json');
/** Set by npm to the script's name. */
const LOWERING = process.env.npm_lifecycle_event === 'i18n:baseline';

const SKIPPED_FILES = [
  /\.test\.tsx?$/,
  /\.d\.ts$/,
  /^src\/test\//,
  /^src\/sdk\/testing\.tsx$/,
  /^src\/ext\/__fixtures__\//,
  /^src\/extensions\//,
  /^src\/pages\/Gallery(Page|More)\.tsx$/,
  /^src\/a11y\/contrastPairs\.ts$/,
];
const UI_NAME =
  /^(title|subtitle|label|header|children|placeholder|alt|description|help|hint|more|tooltip|aria-(label|description|valuetext|roledescription|placeholder))$|(Label|Text|Title|Hint|Help)$/;
const DESCRIPTOR_KEYS = new Set(['id', 'defaultMessage', 'description']);
const EQUALITY = new Set<SyntaxKind>([
  SyntaxKind.EqualsEqualsEqualsToken,
  SyntaxKind.ExclamationEqualsEqualsToken,
  SyntaxKind.EqualsEqualsToken,
  SyntaxKind.ExclamationEqualsToken,
]);
const FALLBACK = new Set<SyntaxKind>([SyntaxKind.QuestionQuestionToken, SyntaxKind.BarBarToken, SyntaxKind.AmpersandAmpersandToken]);
const BRANDS = new Set(['MDMesh']);
const LETTER = /\p{L}/u;
/** Starts with a capitalised word and goes on with another word (not SVG path data such as 'M12 5v14'). */
const SENTENCE = /^\s*\p{Lu}[\p{L}’'.-]*[,:]?\s+[\p{L}"“'(]/u;

export interface Literal {
  text: string;
  line: number;
}

/** A property's or attribute's name, when it is written plainly. */
function nameOf(node: Node): string {
  if (!isPropertyAssignment(node) && !isJsxAttribute(node)) return '';
  const { name } = node;
  return isIdentifier(name) || isStringLiteral(name) || isNoSubstitutionTemplateLiteral(name) ? name.text : '';
}

/** The JSX tag whose attributes hold `attr`. */
function tagOf(attr: Node): string {
  const attrs = attr.parent;
  if (!isJsxAttributes(attrs)) return '';
  const element = attrs.parent;
  return isJsxOpeningElement(element) || isJsxSelfClosingElement(element) ? element.tagName.getText() : '';
}

/** A react-intl descriptor's own fields: an object with a defaultMessage, or FormattedMessage's props. */
function isDescriptorField(node: Node): boolean {
  if (!DESCRIPTOR_KEYS.has(nameOf(node))) return false;
  if (isJsxAttribute(node)) return tagOf(node) === 'FormattedMessage';
  const object = node.parent;
  return isObjectLiteralExpression(object) && object.properties.some((p) => nameOf(p) === 'defaultMessage');
}

/** Where a string's value goes: climbs ( ), { }, ?: arms and ??, ||, && from the literal to the node that uses it. */
function destination(node: Node): Node {
  let at = node;
  for (;;) {
    const up = at.parent;
    const through =
      isParenthesizedExpression(up) ||
      isJsxExpression(up) ||
      (isConditionalExpression(up) && at !== up.condition) ||
      (isBinaryExpression(up) && FALLBACK.has(up.operatorToken.kind));
    if (!through) return up;
    at = up;
  }
}

/** Shown to people: a JSX child, or a UI attribute or property. */
function isShown(to: Node): boolean {
  if (isJsxElement(to) || isJsxFragment(to)) return true;
  return (isJsxAttribute(to) || isPropertyAssignment(to)) && UI_NAME.test(nameOf(to));
}

/** For developers, never shown as such: a console.* argument, an Error's message, a comparison's operand. */
function isForDevelopers(to: Node): boolean {
  if (isCallExpression(to)) {
    const callee = to.expression;
    return isPropertyAccessExpression(callee) && isIdentifier(callee.expression) && callee.expression.text === 'console';
  }
  if (isNewExpression(to)) return isIdentifier(to.expression) && /Error$/.test(to.expression.text);
  return (isBinaryExpression(to) && EQUALITY.has(to.operatorToken.kind)) || isCaseClause(to);
}

function textOf(node: Node): string {
  if (isTemplateExpression(node)) return [node.head.text, ...node.templateSpans.map((s) => s.literal.text)].join(' x ');
  if (isStringLiteral(node) || isNoSubstitutionTemplateLiteral(node)) return node.text;
  return node.getText().trim();
}

/** The UI literals in one file: their text and line. */
export function literalsIn(file: SourceFile): Literal[] {
  const found: Literal[] = [];
  const add = (node: Node, text: string) =>
    found.push({ text, line: file.getLineAndCharacterOfPosition(node.getStart(file)).line + 1 });
  const visit = (node: Node): void => {
    switch (node.kind) {
      case SyntaxKind.ImportDeclaration:
      case SyntaxKind.ExportDeclaration:
      case SyntaxKind.LiteralType:
      case SyntaxKind.ImportType:
        return;
      case SyntaxKind.JsxAttribute:
      case SyntaxKind.PropertyAssignment:
        if (isDescriptorField(node)) return;
        break;
      case SyntaxKind.JsxElement:
        if (isJsxElement(node) && ['code', 'kbd'].includes(node.openingElement.tagName.getText())) return;
        break;
      case SyntaxKind.JsxText: {
        const text = textOf(node);
        if (LETTER.test(text) && !BRANDS.has(text)) add(node, text);
        return;
      }
      case SyntaxKind.StringLiteral:
      case SyntaxKind.NoSubstitutionTemplateLiteral:
      case SyntaxKind.TemplateExpression: {
        const text = textOf(node);
        const to = destination(node);
        if (BRANDS.has(text.trim()) || isForDevelopers(to)) break;
        const isKey = isPropertyAssignment(node.parent) && node.parent.name === node;
        if ((!isKey && isShown(to) && LETTER.test(text)) || SENTENCE.test(text)) {
          add(node, text);
          return;
        }
        break;
      }
    }
    node.forEachChild(visit);
  };
  visit(file);
  return found;
}

/** A word right before a closing "…" or "...": "Saving…", not the "…" of a menu or of text cut short (`${t}…`). */
const TRAILING_ELLIPSIS = /\p{L}(…|\.\.\.)$/u;
/** The same with the "…" character, which code has no use for: any string ending so is text, wherever it goes. */
const TRAILING_ELLIPSIS_CHAR = /\p{L}…$/u;
const PLACEHOLDER = /^(aria-)?placeholder$/;
/** A placeholder (ICU's `{name}`, a template's `${…}`, JSX's `{…}`) right before a closing "…" or "...". */
const PLACEHOLDER_ELLIPSIS = /\}(…|\.\.\.)$/;
const PLACEHOLDER_ELLIPSIS_CHAR = /\}…$/;

/** "Reading {name}…" ends in an ellipsis just as "Saving…" does, but `${t}…` is text cut short: the placeholder only
 * counts when the text has a word of its own. ICU nests (`{n, plural, one {# app} other {# apps}}`), so the innermost
 * placeholders go first. */
function wordsBeside(text: string): boolean {
  let rest = text;
  for (let was = ''; was !== rest; ) [was, rest] = [rest, rest.replace(/\{[^{}]*\}/g, '')];
  return /\p{L}/u.test(rest);
}

/**
 * Text shown to people that ends in an ellipsis: JSX text, a shown string or template or a sentence (as the ratchet
 * counts them, literal or not) and a message's defaultMessage, with "…" or "..."; and any other string or
 * template that ends in a word and "…" (a toast's `'Saving…'`, a const later passed as a label). Labels say what is
 * happening without one ("Saving"; the spinner or placeholder shows it is still going). A field's placeholder keeps
 * its own ("Search devices…").
 */
export function trailingEllipsesIn(file: SourceFile): Literal[] {
  const found: Literal[] = [];
  // `text` is what the node ends with; `whole` is all of it, each placeholder written `{}`.
  const check = (node: Node, text: string, shown: boolean, whole = text) => {
    const word = (shown ? TRAILING_ELLIPSIS : TRAILING_ELLIPSIS_CHAR).test(text.trimEnd());
    const end = shown ? PLACEHOLDER_ELLIPSIS : PLACEHOLDER_ELLIPSIS_CHAR;
    if (word || (end.test(whole.trimEnd()) && wordsBeside(whole))) {
      const line = file.getLineAndCharacterOfPosition(node.getStart(file)).line + 1;
      found.push({ text: (word ? text : whole).trim(), line });
    }
  };
  const visit = (node: Node): void => {
    if (isJsxElement(node) && ['code', 'kbd'].includes(node.openingElement.tagName.getText())) return;
    if (node.kind === SyntaxKind.JsxText) {
      // The element's text up to here, so "Reading {name}…" is seen whole.
      const siblings = isJsxElement(node.parent) || isJsxFragment(node.parent) ? [...node.parent.children] : [node];
      const upTo = siblings.slice(0, siblings.indexOf(node) + 1);
      const whole = upTo.map((c) => (c.kind === SyntaxKind.JsxText ? c.getText() : '{}')).join('');
      check(node, textOf(node), true, whole.replace(/\s+/g, ' '));
    }
    if (isStringLiteral(node) || isNoSubstitutionTemplateLiteral(node) || isTemplateExpression(node)) {
      const to = destination(node);
      const message = isDescriptorField(to) && nameOf(to) === 'defaultMessage';
      const isKey = isPropertyAssignment(node.parent) && node.parent.name === node;
      const shown = message || isShown(to) || SENTENCE.test(textOf(node));
      if (!isKey && !isForDevelopers(to) && !PLACEHOLDER.test(nameOf(to))) {
        // A template's own text after its last ${}: what it ends with.
        const spans = isTemplateExpression(node) ? node.templateSpans : [];
        const end = spans.length ? spans[spans.length - 1].literal.text : textOf(node);
        const whole = isTemplateExpression(node) ? node.head.text + spans.map((sp) => `{}${sp.literal.text}`).join('') : end;
        check(node, end, shown, whole);
      }
    }
    node.forEachChild(visit);
  };
  visit(file);
  return found;
}

/** Per file (a web/-relative path), what `scan` finds (by default its UI literals), for every file the app's tsconfig
 * includes. */
function scanTree(scan: (file: SourceFile) => Literal[] = literalsIn): Record<string, Literal[]> {
  const api = new API({ cwd: WEB });
  try {
    const project = api.updateSnapshot({ openProjects: [join(WEB, 'tsconfig.app.json')] }).getProjects()[0];
    const found: Record<string, Literal[]> = {};
    for (const path of project.rootFiles) {
      const rel = relative(WEB, path).split('\\').join('/');
      if (SKIPPED_FILES.some((re) => re.test(rel))) continue;
      const file = project.program.getSourceFile(path);
      if (!file) throw new Error(`TypeScript returned no source for ${rel}`);
      const literals = scan(file);
      if (literals.length) found[rel] = literals;
    }
    return found;
  } finally {
    api.close();
  }
}

/** What `scan` finds in each snippet, each parsed as its own .tsx file. */
function scanSnippets(scan: (file: SourceFile) => Literal[], ...snippets: string[]): Literal[][] {
  const files = Object.fromEntries(snippets.map((code, i) => [`/v/x${i}.tsx`, code]));
  const api = new API({
    cwd: '/v',
    fs: createVirtualFileSystem({
      ...files,
      '/v/tsconfig.json': JSON.stringify({ compilerOptions: { jsx: 'react-jsx', noLib: true }, files: Object.keys(files) }),
    }),
  });
  try {
    const project = api.updateSnapshot({ openProjects: ['/v/tsconfig.json'] }).getProjects()[0];
    return Object.keys(files).map((path) => scan(project.program.getSourceFile(path) as SourceFile));
  } finally {
    api.close();
  }
}

/** The literals of each snippet. */
const literalsOf = (...snippets: string[]) => scanSnippets(literalsIn, ...snippets);

describe('the literals ratchet', () => {
  const baseline: Record<string, number> = JSON.parse(readFileSync(BASELINE, 'utf8'));
  const found = scanTree();
  const count = (f: string) => found[f]?.length ?? 0;
  const files = [...new Set([...Object.keys(baseline), ...Object.keys(found)])].sort();

  it('adds no untranslated text to any file', () => {
    const over = files
      .filter((f) => count(f) > (baseline[f] ?? 0))
      .map((f) => [`${f}: ${count(f)} (baseline ${baseline[f] ?? 0}):`, ...found[f].map((l) => `  ${l.line}: ${l.text}`)].join('\n'));
    expect(over, 'new UI text must be a react-intl message (web/README.md, "Translatable text")').toEqual([]);
  });

  it.skipIf(LOWERING)('has a baseline no higher than the code', () => {
    const under = files.filter((f) => count(f) < (baseline[f] ?? 0)).map((f) => `${f}: ${count(f)} (baseline ${baseline[f]})`);
    expect(under, 'fewer literals than the baseline: run `npm run i18n:baseline` in web/ and commit it').toEqual([]);
  });

  it.runIf(LOWERING)('lowers the baseline', () => {
    const lowered = Object.fromEntries(files.map((f) => [f, Math.min(baseline[f] ?? 0, count(f))] as const).filter(([, n]) => n > 0));
    expect(found, 'the scan found no literals at all, so it is broken: the baseline stays').not.toEqual({});
    writeFileSync(BASELINE, `${JSON.stringify(lowered, null, 2)}\n`);
  });
});

describe('labels', () => {
  it('end without an ellipsis', () => {
    const found = scanTree(trailingEllipsesIn);
    const listed = Object.entries(found).flatMap(([f, ls]) => ls.map((l) => `${f}:${l.line}: ${l.text}`));
    expect(listed, 'drop the trailing "…": "Saving", not "Saving…" (a placeholder keeps its own)').toEqual([]);
  });

  it('finds a word and "…" in any string, wherever it goes, and "..." only in shown text', () => {
    const [found] = scanSnippets(
      trailingEllipsesIn,
      `
        const L1 = 'Uploading…';
        const rest = 'args...';
        export function f(toast: { push: (k: string, t: string) => void }, p: { verb: string }) {
          toast.push('ok', 'Saving…');
          toast.push('ok', 'saving changes…');
          toast.push('ok', 'Done');
          console.warn('still loading…');
          return [<Button status="Syncing…" pendingLabel={L1} />, \`\${p.verb}…\`];
        }
      `,
    );
    expect(found.map((l) => l.text)).toEqual(['Uploading…', 'Saving…', 'saving changes…', 'Syncing…']);
  });

  it('finds an ellipsis in a label, a status line and a message, not in a placeholder, a menu or cut text', () => {
    const [found] = scanSnippets(
      trailingEllipsesIn,
      `
        import { defineMessages } from 'react-intl';
        const m = defineMessages({ a: { id: 'x.y.deploying', defaultMessage: 'Deploying…' } });
        const cut = (t: string) => \`\${t.slice(0, 40)}…\`;
        export const A = (p: { on: boolean; name: string; n: number }) => (
          <div>
            <Button pendingLabel="Saving…">Save</Button>
            <p>{p.on ? 'Searching F-Droid...' : 'Idle'}</p>
            <span>Adding…</span>
            <span title={\`Wiping \${p.n} devices…\`} />
            <input placeholder="Search devices…" />
            <Menu label="…" />
            <i>{cut(p.name)}</i>
            <b>{p.on ? p.name : \`\${p.name.slice(0, 9)}…\`}</b>
            <code>npm run i18n:extract…</code>
          </div>
        );
      `,
    );
    expect(found.map((l) => l.text)).toEqual(['Deploying…', 'Saving…', 'Searching F-Droid...', 'Adding…', 'devices…']);
  });

  it('finds an ellipsis right after a placeholder in text with words, not in text cut short', () => {
    const [found] = scanSnippets(
      trailingEllipsesIn,
      `
        import { defineMessages } from 'react-intl';
        const m = defineMessages({
          a: { id: 'x.y.reading', defaultMessage: 'Reading {name}…' },
          b: { id: 'x.y.adding', defaultMessage: 'Adding {n, plural, one {# app} other {# apps}}...' },
          c: { id: 'x.y.cut', defaultMessage: '{name}…' },
        });
        export const A = (p: { name: string; toast: (t: string) => void }) => {
          p.toast(\`Removing \${p.name}…\`);
          return (
            <div>
              <span>Reading {p.name}…</span>
              <b>{p.name}…</b>
              <i>{\`\${p.name.slice(0, 9)}…\`}</i>
            </div>
          );
        };
      `,
    );
    const adding = 'Adding {n, plural, one {# app} other {# apps}}...';
    expect(found.map((l) => l.text)).toEqual(['Reading {name}…', adding, 'Removing {}…', 'Reading {}…']);
  });
});

describe('what counts as a literal', () => {
  const texts = (...snippets: string[]) => literalsOf(...snippets).map((ls) => ls.map((l) => l.text));

  it('counts JSX text and children, UI attributes and properties, and sentences', () => {
    expect(
      texts(`
        const help = { label: 'Allow', value: 'allow' };
        const columns = [{ key: 'type', header: 'Type' }];
        const note = 'Couldn’t save the device.';
        const ask = (n: number) => \`Wipe \${n} devices?\`;
        export const A = (p: { on: boolean }) => (
          <section aria-label="Devices" className="v2-card">
            <h1 title={p.on ? 'On' : 'Off'}>No devices yet</h1>
            <b>{p.on ? 'Enabled' : 'Disabled'}</b>
            <>{'Save'}</>
            <Button children="Delete" />
          </section>
        );
      `),
    ).toEqual([
      ['Allow', 'Type', 'Couldn’t save the device.', 'Wipe  x  devices?', 'Devices', 'On', 'Off', 'No devices yet', 'Enabled', 'Disabled', 'Save', 'Delete'],
    ]);
  });

  it('skips messages, code, module paths, types, identifiers, the brand and text for developers', () => {
    expect(
      texts(`
        import { defineMessages, FormattedMessage } from 'react-intl';
        import './Page.css';
        type Group = 'Kiosk appearance';
        const m = defineMessages({ t: { id: 'devices.list.title', defaultMessage: 'All devices', description: 'Page title' } });
        const a = { 'aria-label': intl.formatMessage(m.t) };
        const key = 'hmdm.admin.user';
        console.error(\`Couldn't load the \${key} messages\`);
        const owner = (mode: string) => mode === 'Device owner';
        function fail(kind: string) {
          switch (kind) {
            case 'Work profile': return null;
          }
          throw new Error('Unexpected response from the server');
        }
        export const A = (p: { on: boolean }) => (
          <p className={p.on ? 'is-on' : 'is-off'} data-state="open">
            <FormattedMessage id="devices.list.empty" defaultMessage="No devices yet" description="Empty list" />
            <code>npm run i18n:extract</code> MDMesh {' '}
            <svg><path d="M12 5v14M5 12h14" /></svg>
          </p>
        );
      `),
    ).toEqual([[]]);
  });

  it('gives each literal its line', () => {
    expect(literalsOf('const a = 1;\nexport const A = () => <p>Hello</p>;\n')).toEqual([[{ text: 'Hello', line: 2 }]]);
  });
});
