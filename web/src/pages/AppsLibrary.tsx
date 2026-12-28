import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { FormattedMessage, defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import {
  deleteApplication,
  getAppConfigLinks,
  getApplication,
  getVersions,
  setVersionSha256,
  type Application,
  type ApplicationVersion,
} from '../api/applications';
import { useAuth } from '../auth/AuthContext';
import {
  AppTile,
  Badge,
  Button,
  ButtonLink,
  Card,
  EmptyState,
  ErrorState,
  Field,
  IconApps,
  IconButton,
  IconCheck,
  IconDownload,
  IconShield,
  IconTrash,
  IconWarning,
  Input,
  LabelledSelect,
  Menu,
  Modal,
  Notice,
  SearchInput,
  Skeleton,
  SkeletonRows,
  Table,
  Toggletip,
  Tooltip,
  useMediaQuery,
  useToast,
  type SortDir,
} from '../ui';
import { useStickyValue } from '../ui/useStickyValue';
import { loneButtonItem } from '../ui/loneAction';
import { useRefocusAfterRemove } from '../ui/useRefocusAfterRemove';
import { SHA256_HEX, targetVersion } from '../data/apps';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { withCoreAppsParts } from '../ext/core/lists';
import { ORDER } from '../ext/core/order';
import { useListColumns, useRowActionHelpers, useRowMenu, type PlacedColumn } from '../ext/hosts/lists';
import { usePermission } from '../ext/permissions';
import {
  SOURCE_LABEL,
  errorText,
  missingChecksum,
  partCount,
  sourceOf,
  type LibrarySource as SourceKind,
  type LibraryState,
  type Sources,
  type UsedIn,
} from './appsModel';
import { isHostedHere } from '../data/apps';

type SourceFilter = 'all' | SourceKind;

const NARROW = '(max-width: 900px)';

const messages = defineMessages<{
  usedInNamed: { names: string };
  usedInCount: { count: number };
  usedInFailed: NoMessageValues;
  versionsTrigger: { version: string; name: string };
  versionsTitle: { name: string };
  versionsThing: NoMessageValues;
  versionsLoading: NoMessageValues;
  versionsEmpty: NoMessageValues;
  versionsLatest: NoMessageValues;
  versionsCode: { code: number };
  versionsSplitParts: { count: number };
  versionsMissingChecksum: NoMessageValues;
  versionsClose: NoMessageValues;
  removing: NoMessageValues;
}>({
  usedInNamed: {
    id: 'apps.library.remove.usedIn',
    defaultMessage: 'Used in {names}: remove it there first',
    description: 'A disabled menu item in place of Remove from library; names are one or two configurations',
  },
  usedInCount: {
    id: 'apps.library.remove.usedInCount',
    defaultMessage: 'Used in {count, plural, one {# configuration} other {# configurations}}: remove it there first',
    description: 'A disabled menu item in place of Remove from library',
  },
  usedInFailed: { id: 'apps.library.usedIn.failed', defaultMessage: 'which configurations use these apps' },
  versionsTrigger: {
    id: 'apps.library.versions.trigger',
    defaultMessage: '{version}, view versions for {name}',
    description: 'Accessible label for the version button in a Library row; keeps the visible version first',
  },
  versionsTitle: { id: 'apps.library.versions.title', defaultMessage: 'Versions of {name}' },
  versionsThing: { id: 'apps.library.versions.thing', defaultMessage: 'the app versions' },
  versionsLoading: { id: 'apps.library.versions.loading', defaultMessage: 'Loading versions' },
  versionsEmpty: { id: 'apps.library.versions.empty', defaultMessage: 'No versions stored yet' },
  versionsLatest: { id: 'apps.library.versions.latest', defaultMessage: 'Latest' },
  versionsCode: { id: 'apps.library.versions.code', defaultMessage: 'code {code}' },
  versionsSplitParts: {
    id: 'apps.library.versions.parts',
    defaultMessage: '{count, plural, one {# part} other {# parts}}',
  },
  versionsMissingChecksum: { id: 'apps.library.versions.missingChecksum', defaultMessage: 'Missing checksum' },
  versionsClose: { id: 'apps.library.versions.close', defaultMessage: 'Close' },
  removing: { id: 'apps.library.remove.removing', defaultMessage: 'Removing' },
});

/** The empty library's help: only the ways in and the deploying the role has. */
function emptyLibraryText(sources: Sources, mayUpload: boolean, mayDeploy: boolean): string {
  const custom = mayUpload ? 'Upload an APK or link to one' : 'Link to an APK';
  const ways = sources.fdroid ? `${custom}, or pick an app from F-Droid. ` : sources.custom ? `${custom}. ` : '';
  return ways + (mayDeploy ? 'Apps in the library can be added to a configuration or installed once on chosen devices.' : '');
}

/**
 * Library: every deployable app in the library as a table (cards ≤ 900px), with the missing-checksum
 * notice, and per row Deploy plus the "…" menu (SHA-256 checksum, Remove from library), shown at rest.
 */
export function AppsLibrary({
  tabs,
  library,
  sources,
  onDeploy,
  deployingId,
  usedIn,
  onRetryUsedIn,
}: {
  tabs: ReactNode;
  library: LibraryState;
  /** The source tabs shown: the empty library links to these only. */
  sources: Sources;
  /** "Used in" per app (useUsedIn, kept by the page across tab switches). */
  usedIn: UsedIn;
  /** Asks again where "Used in" failed to load. */
  onRetryUsedIn: () => void;
  /** Left out for a role that may not deploy at all (neither edit_devices nor edit_applications): no Deploy. */
  onDeploy?: (app: Application) => void;
  /** The app whose deploy subject is being resolved. */
  deployingId: number | null;
}) {
  const { apps, error, baseUrl, reload, setApps } = library;
  const toast = useToast();
  const intl = useIntl();
  const { user } = useAuth();
  const narrow = useMediaQuery(NARROW);
  const [q, setQ] = useState('');
  const [filter, setFilter] = useState<SourceFilter>('all');
  const [removing, setRemoving] = useState<number | null>(null);
  const removingRef = useRef(false);
  // "Used in" failed for some apps: one line says so, and stays (Retrying) while Retry asks again, so focus stays on it.
  const usedInFailed = !!apps?.some((a) => usedIn[a.id] === 'error');
  const usedInLoading = !!apps?.some((a) => usedIn[a.id] === undefined);
  const [retryUsedIn, setRetryUsedIn] = useState(false);
  const retryingUsedIn = retryUsedIn && usedInLoading;
  useEffect(() => {
    if (!usedInLoading) setRetryUsedIn(false);
  }, [usedInLoading]);
  const [confirmRemove, setConfirmRemove] = useState<Application | null>(null);
  const [shaFor, setShaFor] = useState<{ app: Application; version: ApplicationVersion } | null>(null);
  // Numbered per opening so each open mounts a fresh VersionsDialog (no stale error/versions flash or dropped focus),
  // while a closing one stays mounted with its last app to play its exit.
  const [versionsState, setVersionsState] = useState<{ app: Application; n: number } | null>(null);
  const versionsOpenings = useRef(0);
  const openVersions = (app: Application) => setVersionsState({ app, n: ++versionsOpenings.current });
  // Dialogs stay mounted while they close, showing what they showed (exit motion).
  const removeShown = useStickyValue(confirmRemove);
  const shaShown = useStickyValue(shaFor);
  const versionsShown = useStickyValue(versionsState);
  // Only extension columns sort (core's never did): null until one is picked.
  const [sort, setSort] = useState<{ key: string; dir: SortDir } | null>(null);
  const extensionColumns = useListColumns('apps');
  const listHelpers = useRowActionHelpers(reload);

  const shown = useMemo(() => {
    if (!apps) return [];
    const needle = q.trim().toLowerCase();
    const matching = apps.filter(
      (a) =>
        (filter === 'all' || sourceOf(a, baseUrl).kind === filter) &&
        (!needle || `${a.name} ${a.pkg}`.toLowerCase().includes(needle)),
    );
    const byExtension = sort && extensionColumns.compare(sort.key, sort.dir);
    return byExtension ? [...matching].sort(byExtension) : matching;
  }, [apps, q, filter, baseUrl, sort, extensionColumns]);

  const missing = useMemo(() => (apps ?? []).filter((a) => missingChecksum(a, baseUrl)), [apps, baseUrl]);

  // The row menu's entry and the missing-checksum notice open the same dialog, so both follow this one check.
  const maySetChecksum = usePermission(CORE_ACTION_ACCESS.setAppChecksum);
  const mayUpload = usePermission(CORE_ACTION_ACCESS.uploadFile);
  const canEditSha = (a: Application) => maySetChecksum && !!a.url && !sourceOf(a, baseUrl).hosted && !a.commonApplication;
  const canRemove = (a: Application) => !a.commonApplication || !!user?.superAdmin;

  // An APK MDMesh doesn't host installs only with a known SHA-256: set it on the version the app installs.
  async function editSha256(app: Application) {
    try {
      const version = targetVersion(app, await getVersions(app.id));
      if (!version?.url) {
        toast.push('err', 'No single APK', 'This app has no single-APK version to set a SHA-256 on.');
        return;
      }
      setShaFor({ app, version });
    } catch (e) {
      toast.push('err', 'Could not load the app versions', errorText(e));
    }
  }

  // After a removal, focus goes to the next app rather than falling to the page with the removed row's "…".
  const removeFocus = useRefocusAfterRemove();
  const cancelRemove = () => {
    removeFocus.forget();
    setConfirmRemove(null);
  };

  // #66: removing a library record never uninstalls the app; refuse while a configuration still uses it.
  async function askRemove(app: Application) {
    try {
      const links = await getAppConfigLinks(app.id);
      const active = links.filter((l) => l.id != null);
      if (active.length > 0) {
        const names = active.map((l) => l.configurationName || `Configuration ${l.configurationId}`);
        toast.push(
          'err',
          'App is still in use',
          `Remove it from ${names.join(', ')} before deleting the Library record. This does not uninstall the app from devices.`,
        );
        removeFocus.forget();
        return;
      }
      setConfirmRemove(app);
    } catch (e) {
      removeFocus.forget();
      toast.push('err', 'Remove failed', errorText(e));
    }
  }

  async function remove(app: Application) {
    if (removingRef.current) return;
    removingRef.current = true;
    setRemoving(app.id);
    try {
      await deleteApplication(app.id);
      setConfirmRemove(null);
      setApps((cur) => cur.filter((a) => a.id !== app.id));
      toast.push('ok', 'Removed from Library', `${app.name} — devices keep the installed app.`);
    } catch (e) {
      removeFocus.forget();
      const key = e instanceof Error ? e.message : '';
      toast.push('err', 'Remove failed', /config\.reference\.exists/.test(key) ? 'A configuration still uses this app.' : errorText(e));
    } finally {
      removingRef.current = false;
      setRemoving(null);
    }
  }

  /** Why Remove is offered as a disabled line: the configurations already known to use the app. */
  const usedInReason = (a: Application) => {
    const u = usedIn[a.id];
    if (!Array.isArray(u) || u.length === 0) return null;
    return u.length <= 2
      ? intl.formatMessage(messages.usedInNamed, { names: intl.formatList(u, { type: 'conjunction' }) })
      : intl.formatMessage(messages.usedInCount, { count: u.length });
  };

  // The "…" menu comes from the registry: core's entries (ext/core/lists.tsx) pick these out of the helpers.
  const helpers = withCoreAppsParts(listHelpers, {
    row: {
      checksum: (a) =>
        canEditSha(a)
          ? { key: 'sha', label: 'SHA-256 checksum', icon: <IconShield size={15} />, onSelect: () => void editSha256(a) }
          : null,
      remove: (a) => {
        if (!canRemove(a)) return null;
        // Already known to be in use: say where, rather than ask the server to refuse. While "Used in" is loading or
        // failed, Remove asks the server first (askRemove), as before.
        const reason = usedInReason(a);
        return {
          key: 'remove',
          label: removing === a.id ? 'Removing' : 'Remove from library',
          textValue: 'Remove from library',
          icon: <IconTrash size={15} />,
          danger: true,
          disabled: removing != null && !reason,
          reason: reason ?? undefined,
          onSelect: () => {
            removeFocus.remember();
            void askRemove(a);
          },
        };
      },
    },
  });
  const rowMenu = useRowMenu('apps', helpers);
  // Without Deploy and any menu entry for the role, the table has no Actions column (as on Devices).
  const hasActions = !!onDeploy || rowMenu.available;

  const actions = (a: Application, size: 'xs' | 'sm' = 'xs') => {
    const items = rowMenu.items(a);
    const single = loneButtonItem(items);
    const busy = deployingId === a.id;
    return (
      <div className="v2-rowactions">
        {onDeploy ? (
          <Tooltip content={busy ? 'Opening' : 'Deploy'}>
            <IconButton
              label={`Deploy ${a.name}`}
              size={size}
              onClick={() => onDeploy(a)}
              // Not disabled while it opens: focus must stay on the button so the dialog can return it there.
              aria-busy={busy || undefined}
            >
              <IconDownload size={14} />
            </IconButton>
          </Tooltip>
        ) : null}
        {single ? (
          <Button
            size="sm"
            variant="ghost"
            icon={single.icon}
            disabled={single.disabled}
            onClick={single.onSelect}
            // The visible words first ("Removing" while busy), then the app (one such button per row; 2.5.3).
            aria-label={`${typeof single.label === 'string' ? single.label : (single.textValue ?? '')} ${a.name}`.trim()}
          >
            {single.label}
          </Button>
        ) : items.length > 0 ? (
          <Menu label={`More for ${a.name}`} iconSize={size} items={items} />
        ) : null}
      </div>
    );
  };

  const appCell = (a: Application) => (
    <div className="v2-apps-lib__app">
      <AppTile name={a.name} size={32} />
      <span className="v2-apps-lib__text">
        <span className="v2-apps-lib__name">{a.name}</span>
        <span className="v2-apps-lib__pkg">{a.pkg}</span>
      </span>
    </div>
  );

  const sourceCell = (a: Application) => {
    const s = sourceOf(a, baseUrl);
    return (
      <div className="v2-apps-lib__src">
        <span>{SOURCE_LABEL[s.kind]}</span>
        {s.note ? (
          <span className="v2-apps-lib__srcnote">{s.note}</span>
        ) : null}
      </div>
    );
  };

  const checksumCell = (a: Application) =>
    missingChecksum(a, baseUrl) ? (
      <Toggletip className="v2-apps-lib__badge" content="Not hosted by MDMesh and no SHA-256: devices refuse to install it.">
        <Badge tone="warn" size="md">
          Missing
        </Badge>
      </Toggletip>
    ) : (
      <Toggletip
        className="v2-apps-lib__badge"
        content={
          sourceOf(a, baseUrl).hosted
            ? 'MDMesh hosts this file and works out its SHA-256; devices check the download against it.'
            : 'Devices check the download against the stored SHA-256.'
        }
      >
        <Badge tone="ok" size="md" icon={<IconCheck size={12} />}>
          Verified
        </Badge>
      </Toggletip>
    );

  const usedCell = (a: Application) => {
    const u = usedIn[a.id];
    if (u === undefined) return <Skeleton width="96px" />;
    if (u === 'error') return <span className="v2-apps-lib__muted">—</span>;
    if (u.length === 0) return <span className="v2-apps-lib__muted">Not used yet</span>;
    // Every name, wrapped: a "+2" would hide the rest where a phone can't reach them.
    return <span className="v2-apps-lib__used">{u.join(', ')}</span>;
  };

  const versionCell = (a: Application) =>
    a.version ? (
      <button
        type="button"
        className="v2-apps-lib__verbtn"
        aria-label={intl.formatMessage(messages.versionsTrigger, { version: a.version, name: a.name })}
        onClick={() => openVersions(a)}
      >
        {a.version}
      </button>
    ) : (
      '—'
    );

  // Core's columns are the page's own; extension columns take their places among them (ORDER.appsColumn).
  const C = ORDER.appsColumn;
  const coreColumns: PlacedColumn<Application>[] = [
    { key: 'app', order: C.app, header: 'App', cell: appCell },
    { key: 'version', order: C.version, header: 'Version', mono: true, cell: versionCell },
    { key: 'source', order: C.source, header: 'Source', cell: sourceCell },
    { key: 'checksum', order: C.checksum, header: 'Checksum', cell: checksumCell },
    { key: 'used', order: C.usedIn, header: 'Used in', cell: usedCell },
  ];
  const columns = extensionColumns.place(
    coreColumns,
    hasActions ? [{ key: 'actions', header: 'Actions', headerHidden: true, shrink: true, cell: actions }] : [],
  );
  const onSort = (key: string) =>
    setSort((cur) => ({ key, dir: cur?.key === key && cur.dir === 'ascending' ? 'descending' : 'ascending' }));

  const first = missing[0];
  const filtering = q.trim() !== '' || filter !== 'all';
  // X7: search and the Source filter only once there is something to search.
  const hasApps = !!apps && apps.length > 0;

  let body: ReactNode;
  if (apps === null) {
    // A failed first load: the error and its Retry say it all.
    body = error !== null ? null : (
      <Card padding="none" clip aria-busy="true">
        <SkeletonRows count={6} label="Loading apps" />
      </Card>
    );
  } else if (apps.length === 0) {
    body = error !== null ? null : (
      <Card>
        <EmptyState
          icon={<IconApps />}
          title="No apps in the library yet"
          action={
            sources.custom || sources.fdroid ? (
              <>
                {sources.custom ? (
                  <ButtonLink to="?source=custom" variant="primary">
                    Add your own app
                  </ButtonLink>
                ) : null}
                {sources.fdroid ? <ButtonLink to="?source=fdroid">Browse F-Droid</ButtonLink> : null}
              </>
            ) : undefined
          }
        >
          {emptyLibraryText(sources, mayUpload, !!onDeploy) || null}
        </EmptyState>
      </Card>
    );
  } else if (narrow) {
    body =
      shown.length === 0 ? (
        <Card>
          <EmptyState icon={<IconApps />} title="No apps match your search" />
        </Card>
      ) : (
        <ul className="v2-apps-libcards" aria-label="Library">
          {shown.map((a) => (
            <li key={a.id} className="v2-apps-libcard">
              <div className="v2-apps-libcard__top">
                {appCell(a)}
                {hasActions ? actions(a, 'sm') : null}
              </div>
              <dl className="v2-apps-libcard__facts">
                <div>
                  <dt>Version</dt>
                  <dd className="v2-num">{versionCell(a)}</dd>
                </div>
                <div>
                  <dt>Source</dt>
                  <dd>{sourceCell(a)}</dd>
                </div>
                <div>
                  <dt>Checksum</dt>
                  <dd>{checksumCell(a)}</dd>
                </div>
                <div>
                  <dt>Used in</dt>
                  <dd>{usedCell(a)}</dd>
                </div>
              </dl>
            </li>
          ))}
        </ul>
      );
  } else {
    body = (
      <Card padding="none" clip aria-label="Library">
        <Table
          aria-label="Library"
          columns={columns}
          rows={shown}
          rowKey={(a) => a.id}
          minWidth={900}
          empty={filtering ? 'No apps match your search.' : 'No apps in the library yet.'}
          sort={{ key: sort?.key ?? '', dir: sort?.dir ?? 'ascending', onSort }}
          className="v2-apps-lib__table"
        />
      </Card>
    );
  }

  return (
    <>
      <div className="v2-apps-toolbar">
        {tabs}
        {hasApps ? (
          <>
            <span className="v2-apps-toolbar__spacer" />
            <SearchInput
              className="v2-apps-lib__search"
              aria-label="Search the library"
              placeholder="Search name or package"
              value={q}
              onChange={setQ}
            />
            <LabelledSelect label="Source" value={filter} onChange={(e) => setFilter(e.target.value as SourceFilter)}>
              <option value="all">All</option>
              <option value="uploaded">{SOURCE_LABEL.uploaded}</option>
              <option value="link">{SOURCE_LABEL.link}</option>
              <option value="bundle">{SOURCE_LABEL.bundle}</option>
              <option value="fdroid">{SOURCE_LABEL.fdroid}</option>
            </LabelledSelect>
          </>
        ) : null}
      </div>

      {error !== null ? <ErrorState thing="the app library" detail={error || undefined} onRetry={reload} /> : null}
      {usedInFailed || retryingUsedIn ? (
        <ErrorState
          thing={intl.formatMessage(messages.usedInFailed)}
          retrying={retryingUsedIn}
          onRetry={() => {
            setRetryUsedIn(true);
            onRetryUsedIn();
          }}
        />
      ) : null}

      {first ? (
        <Notice
          tone="warn"
          aria-label="Missing checksum"
          icon={<IconWarning size={16} />}
          action={
            canEditSha(first) ? (
              <Button size="sm" onClick={() => void editSha256(first)}>
                Add checksum
              </Button>
            ) : undefined
          }
        >
          <span>
            {missing.length === 1 ? (
              <>
                <strong>{first.name} has no SHA-256 checksum.</strong> Devices only install a linked file they can check
                against it.{maySetChecksum ? ' Add the checksum before deploying it.' : ''}
              </>
            ) : (
              <>
                <strong>
                  {first.name} and {missing.length - 1} other app{missing.length === 2 ? '' : 's'} have no SHA-256
                  checksum.
                </strong>{' '}
                Devices only install a linked file they can check against its checksum.
                {maySetChecksum ? ' Add the checksums before deploying them.' : ''}
              </>
            )}
          </span>
        </Notice>
      ) : null}

      {body}

      {versionsShown ? (
        <VersionsDialog
          key={versionsShown.n}
          open={versionsState !== null}
          app={versionsShown.app}
          baseUrl={baseUrl}
          onClose={() => setVersionsState(null)}
        />
      ) : null}

      {shaShown ? (
        <Sha256Dialog
          open={shaFor !== null}
          app={shaShown.app}
          version={shaShown.version}
          onClose={() => setShaFor(null)}
          onSaved={() => {
            const id = shaShown.app.id;
            setShaFor(null);
            setApps((cur) => cur.map((a) => (a.id === id ? { ...a, hasApkHash: true } : a)));
          }}
        />
      ) : null}

      <Modal
        open={confirmRemove !== null}
        onClose={removing !== null ? () => undefined : cancelRemove}
        role="alertdialog"
        size="sm"
        title={removeShown ? `Remove ${removeShown.name} from the library?` : ''}
        footer={
          <>
            <Button size="lg" disabled={removing !== null} onClick={cancelRemove}>
              Cancel
            </Button>
            <Button
              size="lg"
              variant="danger-primary"
              pending={removing !== null}
              pendingLabel={intl.formatMessage(messages.removing)}
              onClick={() => confirmRemove && void remove(confirmRemove)}
            >
              Remove from library
            </Button>
          </>
        }
      >
        <p className="v2-apps-modaltext">
          This deletes its library record and the APK files MDMesh hosts for it, unless another library entry uses them.
          Devices keep the installed app.
        </p>
      </Modal>
    </>
  );
}

/** Store the SHA-256 of the version an app installs (classic Sha256Modal). */
function Sha256Dialog({
  open,
  app,
  version,
  onClose,
  onSaved,
}: {
  /** False while it plays its exit (kept mounted with its last app). */
  open: boolean;
  app: Application;
  version: ApplicationVersion;
  onClose: () => void;
  onSaved: () => void;
}) {
  const toast = useToast();
  const [value, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  // Each opening starts empty.
  useEffect(() => {
    if (open) setValue('');
  }, [open, version.id]);
  const trimmed = value.trim();
  const valid = SHA256_HEX.test(trimmed);

  async function save() {
    if (!valid) return;
    setBusy(true);
    try {
      await setVersionSha256(version.id, trimmed.toLowerCase());
      toast.push('ok', 'SHA-256 saved', `${app.name} can now be installed; devices verify the APK against it.`);
      onSaved();
    } catch (e) {
      toast.push('err', 'Could not save the SHA-256', errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      open={open}
      onClose={() => !busy && onClose()}
      dismissOnBackdrop={false}
      title={`SHA-256 checksum for ${app.name}`}
      description="Devices check the downloaded file against it before they install."
      footer={
        <>
          <Button size="lg" onClick={onClose} disabled={busy}>
            Cancel
          </Button>
          <Button
            size="lg"
            variant="primary"
            type="submit"
            form="v2-apps-sha"
            disabled={!valid}
            disabledReason={
              <FormattedMessage id="apps.library.sha.invalid" defaultMessage="Enter the 64-character hexadecimal checksum." />
            }
            pending={busy}
            pendingLabel="Saving"
          >
            Save
          </Button>
        </>
      }
    >
      <form
        id="v2-apps-sha"
        className="v2-apps-shaform"
        onSubmit={(e) => {
          e.preventDefault();
          void save();
        }}
      >
        <p className="v2-apps-shaform__url">{version.url}</p>
        <Field
          label="SHA-256 (64 hex characters)"
          error={trimmed !== '' && !valid ? 'Enter the SHA-256 as 64 hex characters (0-9, a-f).' : undefined}
          help={version.apkHash ? 'A checksum is already stored; this one replaces it.' : undefined}
        >
          <Input mono value={value} onChange={(e) => setValue(e.target.value)} autoComplete="off" spellCheck={false} />
        </Field>
      </form>
    </Modal>
  );
}

/** Read-only list of stored versions for one Library app, loaded on demand when the operator clicks its version. */
function VersionsDialog({
  open,
  app,
  baseUrl,
  onClose,
}: {
  open: boolean;
  app: Application;
  baseUrl: string | null;
  onClose: () => void;
}) {
  const intl = useIntl();
  const [versions, setVersions] = useState<ApplicationVersion[] | null>(null);
  const [latestVersionId, setLatestVersionId] = useState<number | undefined>(app.latestVersion);
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (!open) return;
    let cancelled = false;
    setVersions(null);
    setError(null);
    Promise.all([getVersions(app.id), getApplication(app.id).catch(() => null)])
      .then(([list, freshApp]) => {
        if (cancelled) return;
        setLatestVersionId(freshApp?.latestVersion ?? app.latestVersion);
        setVersions(list);
      })
      .catch((e) => {
        if (!cancelled) setError(errorText(e));
      });
    return () => {
      cancelled = true;
    };
  }, [open, app.id, app.latestVersion, attempt]);

  const ordered = useMemo(() => {
    if (!versions) return [];
    return [...versions].sort((a, b) => {
      const aLatest = a.id === latestVersionId ? 1 : 0;
      const bLatest = b.id === latestVersionId ? 1 : 0;
      if (aLatest !== bLatest) return bLatest - aLatest;
      return (b.versionCode ?? 0) - (a.versionCode ?? 0) || b.id - a.id;
    });
  }, [versions, latestVersionId]);

  return (
    <Modal
      open={open}
      onClose={onClose}
      size="sm"
      title={intl.formatMessage(messages.versionsTitle, { name: app.name })}
      description={app.pkg}
      footer={
        <Button size="lg" onClick={onClose}>
          {intl.formatMessage(messages.versionsClose)}
        </Button>
      }
    >
      {error !== null ? (
        <ErrorState
          thing={intl.formatMessage(messages.versionsThing)}
          detail={error || undefined}
          onRetry={() => setAttempt((n) => n + 1)}
        />
      ) : versions === null ? (
        <SkeletonRows count={3} compact label={intl.formatMessage(messages.versionsLoading)} />
      ) : ordered.length === 0 ? (
        <EmptyState bare title={intl.formatMessage(messages.versionsEmpty)} />
      ) : (
        <ul className="v2-apps-versions">
          {ordered.map((v) => {
            const parts = partCount(v.parts);
            const hosted = parts > 0 || isHostedHere(v.url, baseUrl);
            const missingSha = !!v.url && !hosted && !v.apkHash;
            const meta: string[] = [];
            if (v.versionCode != null && v.versionCode > 0) {
              meta.push(intl.formatMessage(messages.versionsCode, { code: v.versionCode }));
            }
            if (parts > 1) {
              meta.push(intl.formatMessage(messages.versionsSplitParts, { count: parts }));
            }
            return (
              <li key={v.id} className="v2-apps-versions__item">
                <span className="v2-apps-versions__main">
                  <span className="v2-apps-versions__ver">{v.version || '—'}</span>
                  {v.id === latestVersionId ? (
                    <Badge tone="ok" size="xs">
                      {intl.formatMessage(messages.versionsLatest)}
                    </Badge>
                  ) : null}
                  {missingSha ? (
                    <Badge tone="warn" size="xs">
                      {intl.formatMessage(messages.versionsMissingChecksum)}
                    </Badge>
                  ) : null}
                </span>
                {meta.length > 0 ? <span className="v2-apps-versions__meta">{meta.join(' · ')}</span> : null}
              </li>
            );
          })}
        </ul>
      )}
    </Modal>
  );
}
