// Which notes a console shows (bundle.ts), and the seen marks when the browser's storage refuses (seen.ts).
import { describe, expect, it, vi } from 'vitest';
import { loadGap, releaseNotesUrl, UNRELEASED, whatsNewTarget } from './bundle';
import { isSeen, markSeen, readHistoryAgain, seenKey, sinceVersion, whatsNewOnSignIn } from './seen';

const bundled = vi.hoisted(() => ({ hasUnreleased: false }));
vi.mock('virtual:mdmesh-changelog', () => {
  // In the file's order: 0.5.2, a maint patch, was released after 0.6.0. 0.3.6 is listed but doesn't load.
  const versions = ['0.6.2', '0.6.1', '0.5.2', '0.6.0', '0.4.0', '0.3.7', '0.3.6'];
  const loaded = versions.filter((v) => v !== '0.3.6');
  const sections = Object.fromEntries(loaded.map((v) => [v, { version: v, date: null, body: `Fixes\n- ${v}.` }]));
  return {
    versions,
    get hasUnreleased() {
      return bundled.hasUnreleased;
    },
    load: async () => ({ sections, unreleased: { version: null, date: null, body: 'New\n- Next.' } }),
  };
});

describe('whatsNewTarget', () => {
  it('takes the server’s version first, then the build’s, the first one this build has notes for', () => {
    expect(whatsNewTarget(['0.4.0', '0.3.7'])).toEqual({ id: '0.4.0', version: '0.4.0' });
    expect(whatsNewTarget(['0.9.9', '0.3.7'])).toEqual({ id: '0.3.7', version: '0.3.7' });
    // The supervisor unreachable: the build's version (VITE_APP_VERSION).
    expect(whatsNewTarget([undefined, '0.3.7'])).toEqual({ id: '0.3.7', version: '0.3.7' });
    expect(whatsNewTarget([null, null])).toBeNull();
  });

  it('reads a "v" prefix, and takes only release versions', () => {
    expect(whatsNewTarget(['v0.4.0'])).toEqual({ id: '0.4.0', version: '0.4.0' });
    expect(whatsNewTarget(['0.4.0-rc.1', 'dev', '0.0.0'])).toBeNull();
  });

  it('shows Unreleased in a dev build that has it, whatever the version', () => {
    bundled.hasUnreleased = true;
    try {
      expect(whatsNewTarget(['0.4.0'])).toBe(UNRELEASED);
      expect(whatsNewTarget([])).toBe(UNRELEASED);
    } finally {
      bundled.hasUnreleased = false;
    }
  });

  it('links the GitHub release of a version, and the fragments for Unreleased', () => {
    expect(releaseNotesUrl({ id: '0.4.0', version: '0.4.0' })).toBe('https://github.com/MDMesh-app/MDMesh/releases/tag/v0.4.0');
    expect(releaseNotesUrl(UNRELEASED)).toBe('https://github.com/MDMesh-app/MDMesh/tree/main/changes');
  });
});

describe('seen marks without storage', () => {
  it('never opens by itself and never throws when localStorage refuses', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('denied');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('denied');
    });
    readHistoryAgain();
    expect(isSeen('0.4.0')).toBe(false);
    expect(whatsNewOnSignIn('0.4.0')).toBe('fresh');
    expect(() => markSeen('0.4.0')).not.toThrow();
  });

  it('doesn’t open by itself when storage reads but won’t write, and remembers seen for the page load', () => {
    // A browser with history (the stored sign-in reads fine) whose storage refuses every write.
    localStorage.setItem('hmdm.admin.user', '{}');
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota');
    });
    readHistoryAgain();
    // Opening it would happen again on every page load, since "seen" can't be kept: it is remembered instead.
    expect(whatsNewOnSignIn('0.4.0')).toBe('fresh');
    markSeen('0.4.0');
    expect(isSeen('0.4.0')).toBe(true);
    expect(whatsNewOnSignIn('0.4.0')).toBe('seen');
    // Memory is this page load's only: the next one starts without it.
    readHistoryAgain();
    expect(isSeen('0.4.0')).toBe(false);
  });

  it('keeps this page load’s marks for "since" and a Roll back when storage refuses', () => {
    for (const m of ['getItem', 'setItem', 'key'] as const) {
      vi.spyOn(Storage.prototype, m).mockImplementation(() => {
        throw new Error('denied');
      });
    }
    readHistoryAgain();
    markSeen('0.6.0');
    expect(sinceVersion('0.6.2')).toBe('0.6.0');
    expect(whatsNewOnSignIn('0.5.2')).toBe('seen');
  });

  it('opens by itself with storage that writes, after an upgrade', () => {
    localStorage.setItem('hmdm.admin.user', '{}');
    readHistoryAgain();
    expect(whatsNewOnSignIn('0.4.0')).toBe('show');
  });
});

describe('the releases What’s new shows (loadGap)', () => {
  const target = (v: string) => ({ id: v, version: v });
  const seen = (...vs: string[]) => {
    for (const v of vs) localStorage.setItem(seenKey(v), 'seen');
    readHistoryAgain();
  };
  const versions = async (v: string, known: string[] = []) => {
    const gap = await loadGap(target(v), known);
    return gap && { since: gap.since, versions: gap.sections.map((s) => s.version), missing: gap.missing };
  };

  it('shows the target alone in a browser with no history', async () => {
    readHistoryAgain();
    expect(await versions('0.6.2')).toEqual({ since: null, versions: ['0.6.2'], missing: [] });
  });

  it('shows every release after the newest one this browser saw, by version, not by the file’s order', async () => {
    seen('0.4.0', '0.3.7');
    expect(await versions('0.6.2')).toEqual({ since: '0.4.0', versions: ['0.6.2', '0.6.1', '0.6.0', '0.5.2'], missing: [] });
    // A release whose notes don't load is left out; the target's own decide whether there is anything to show.
    localStorage.clear();
    seen('0.3.5');
    expect((await versions('0.4.0'))?.versions).toEqual(['0.4.0', '0.3.7']);
    expect(await loadGap(target('0.3.6'), [])).toBeNull();
  });

  it('takes a seen version this console has no notes for as the start, and never the target itself', async () => {
    seen('0.5.9', '0.6.2');
    expect(sinceVersion('0.6.2')).toBe('0.5.9');
    expect((await versions('0.6.2'))?.versions).toEqual(['0.6.2', '0.6.1', '0.6.0']);
    expect(sinceVersion('0.4.0')).toBeNull();
  });

  it('lists a known release in the gap whose notes this console doesn’t carry, newer than the target too', async () => {
    seen('0.4.0');
    // The update came from 0.5.9 (a maint release this CHANGELOG lacks); the server runs 0.6.3, newer than these notes.
    expect((await versions('0.6.2', ['0.6.3', '0.5.9', 'v0.5.9', '0.3.9', null as unknown as string]))?.missing).toEqual(['0.6.3', '0.5.9']);
    // Without a start, only a version newer than the target is missing: one older isn't in the gap.
    localStorage.clear();
    readHistoryAgain();
    expect((await versions('0.6.2', ['0.6.3', '0.5.9']))?.missing).toEqual(['0.6.3']);
  });

  it('shows Unreleased alone in a dev build', async () => {
    seen('0.4.0');
    const gap = await loadGap(UNRELEASED, ['0.6.3']);
    expect(gap).toEqual({ since: null, sections: [{ version: null, date: null, body: 'New\n- Next.' }], missing: [] });
  });
});

describe('a Roll back', () => {
  it('opens nothing by itself for a version older than one this browser has seen', () => {
    localStorage.setItem('hmdm.admin.user', '{}');
    localStorage.setItem(seenKey('0.6.2'), 'seen');
    localStorage.setItem(seenKey('unreleased'), 'seen');
    readHistoryAgain();
    expect(whatsNewOnSignIn('0.6.1')).toBe('seen');
    expect(whatsNewOnSignIn('0.6.3')).toBe('show');
  });

  it('counts only release versions: a newer-looking key that isn’t one is no Roll back', () => {
    localStorage.setItem('hmdm.admin.user', '{}');
    localStorage.setItem(seenKey('0.6.0'), 'seen');
    // compareVersions orders "0.7" after 0.6.2, but no release is called that.
    localStorage.setItem(seenKey('0.7'), 'seen');
    readHistoryAgain();
    expect(whatsNewOnSignIn('0.6.2')).toBe('show');
    expect(sinceVersion('0.6.2')).toBe('0.6.0');
  });
});
