// The configuration editor's assigned-apps table, with search, an "On devices" filter and a sort once the list is
// long. The controls only choose which rows show and in what order: every edit goes to the editor's draft by app id,
// so what is saved, the changed count and the leave guard never depend on them.
import { useId, useRef, useState, type ReactNode } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import type { ConfigApp } from '../../api/configurations';
import {
  AppTile,
  breakAfter,
  Button,
  Checkbox,
  EmptyState,
  IconButton,
  IconClose,
  IconSearch,
  LabelledSelect,
  SearchInput,
  Segmented,
  Select,
  SkeletonRows,
  Table,
  type Column,
} from '../../ui';

/** Lists this long or shorter show no search, filter or sort, and keep their stored order. */
export const APP_CONTROLS_THRESHOLD = 8;

type StateFilter = 'all' | 'install' | 'skip' | 'remove';
type SortKey = 'name' | 'pkg' | 'state';

/** The `action` values (On devices): 1 Install, 0 Do not install, 2 Remove. */
const ACTION: Record<Exclude<StateFilter, 'all'>, number> = { install: 1, skip: 0, remove: 2 };
/** Sort by state in the filter's order: Install, Do not install, Remove, then anything else. */
const STATE_RANK: Record<number, number> = { 1: 0, 0: 1, 2: 2 };

const SORT_LABEL: Record<SortKey, string> = { name: 'Name', pkg: 'Package', state: 'On devices' };
const text = defineMessages<{
  actionColumn: NoMessageValues;
  kioskColumn: NoMessageValues;
  removeHelp: NoMessageValues;
  control: { column: string; app: string };
}>({
  actionColumn: { id: 'configEditor.apps.actionColumn', defaultMessage: 'On devices' },
  kioskColumn: { id: 'configEditor.apps.kioskColumn', defaultMessage: 'Show in kiosk' },
  removeHelp: {
    id: 'configEditor.apps.removeActionHelp',
    defaultMessage: 'Takes the app out of this configuration. Only the legacy launcher uninstalls it.',
  },
  control: {
    id: 'configEditor.apps.controlName',
    defaultMessage: '{column}, {app}',
    description: 'The name of a control in an app\'s row: its column header, then the app, e.g. "On devices, Chrome".',
  },
});

const actionOf = (a: ConfigApp) => a.action ?? 1;
const nameOf = (a: ConfigApp) => a.name ?? a.pkg ?? `#${a.id}`;
const collator = new Intl.Collator(undefined, { sensitivity: 'base', numeric: true });

export interface AssignedAppsProps {
  /** The draft's assigned apps. */
  apps: ConfigApp[];
  /** The assigned apps have loaded, or failed to (`error`). */
  ready: boolean;
  error: boolean;
  readOnly: boolean;
  /** Kiosk mode is on: the Show in kiosk column. */
  kioskColumn: boolean;
  onAction: (id: number, action: number) => void;
  onKioskVisibility: (id: number, shown: boolean) => void;
  onRemove: (id: number) => void;
  /** Optional controls rendered within an installed app's App cell. */
  renderAppDetails?: (app: ConfigApp) => ReactNode;
  /** Changes when the editor discards its edits: the rows are filed again by their restored state. */
  resetKey: number;
}

export function AssignedApps({
  apps,
  ready,
  error,
  readOnly,
  kioskColumn,
  onAction,
  onKioskVisibility,
  onRemove,
  renderAppDetails,
  resetKey,
}: AssignedAppsProps) {
  const [q, setQ] = useState('');
  const [filter, setFilter] = useState<StateFilter>('all');
  const [sort, setSort] = useState<SortKey>('name');
  const searchRef = useRef<HTMLInputElement>(null);
  const intl = useIntl();
  const actionHeader = intl.formatMessage(text.actionColumn);
  const kioskHeader = intl.formatMessage(text.kioskColumn);

  // Each app's state when the view last changed (search, filter, sort, Discard). Rows are filtered and sorted by it,
  // so a row edited to a state the filter hides stays where it is until the view changes; an app added since has
  // none, and shows whatever the filter.
  const capture = () => new Map(apps.map((a) => [a.id, actionOf(a)]));
  const [filed, setFiled] = useState<ReadonlyMap<number, number>>(() => new Map());
  const [filedFor, setFiledFor] = useState(resetKey);
  if (filedFor !== resetKey) {
    setFiledFor(resetKey);
    setFiled(capture());
  }
  // A change of view files the rows again; the same value again (Segmented repeats one on Home/End) is no change.
  const view =
    <T,>(set: (v: T) => void, current: T) =>
    (v: T) => {
      if (Object.is(v, current)) return;
      set(v);
      setFiled(capture());
    };

  const controls = ready && apps.length > APP_CONTROLS_THRESHOLD;
  // The controls come and go as the list crosses the threshold: each time, the view starts again from every app,
  // so a filter left from before doesn't come back over states changed while it was hidden.
  const [hadControls, setHadControls] = useState(controls);
  if (hadControls !== controls) {
    setHadControls(controls);
    setQ('');
    setFilter('all');
    setFiled(capture());
  }
  const needle = controls ? q.trim().toLowerCase() : '';
  const shownFilter: StateFilter = controls ? filter : 'all';
  const filtering = needle !== '' || shownFilter !== 'all';
  const stateOf = (a: ConfigApp) => filed.get(a.id) ?? actionOf(a);

  const rows = apps.filter(
    (a) =>
      !filed.has(a.id) ||
      ((!needle || (a.name ?? '').toLowerCase().includes(needle) || (a.pkg ?? '').toLowerCase().includes(needle)) &&
        (shownFilter === 'all' || stateOf(a) === ACTION[shownFilter])),
  );
  if (controls) {
    const byName = (x: ConfigApp, y: ConfigApp) => collator.compare(nameOf(x), nameOf(y));
    const rank = (a: ConfigApp) => STATE_RANK[stateOf(a)] ?? 3;
    rows.sort(
      sort === 'pkg'
        ? // An app without a package goes last.
          (x, y) => Number(!x.pkg) - Number(!y.pkg) || collator.compare(x.pkg ?? '', y.pkg ?? '') || byName(x, y)
        : sort === 'state'
          ? (x, y) => rank(x) - rank(y) || byName(x, y)
          : byName,
    );
  }

  const count = (f: Exclude<StateFilter, 'all'>) => apps.filter((a) => actionOf(a) === ACTION[f]).length;
  const clear = () => {
    setQ('');
    setFilter('all');
    setFiled(capture());
    searchRef.current?.focus();
  };

  const edit = { readOnly, onAction, onKioskVisibility, onRemove };
  const columns: Column<ConfigApp>[] = [
    { key: 'app', header: 'App', className: 'v2-cfged-apps__app', cell: (a) => <AppCell app={a} details={renderAppDetails?.(a)} /> },
    {
      key: 'action',
      header: actionHeader,
      shrink: true,
      className: 'v2-cfged-apps__action',
      cell: (a) => (
        <StackedControl header={actionHeader}>
          <ActionCell app={a} column={actionHeader} {...edit} />
        </StackedControl>
      ),
    },
    ...(kioskColumn
      ? [
          {
            key: 'kiosk',
            header: kioskHeader,
            shrink: true,
            className: 'v2-cfged-apps__kiosk',
            cell: (a: ConfigApp) => (
              <StackedControl header={kioskHeader}>
                <KioskCell app={a} column={kioskHeader} {...edit} />
              </StackedControl>
            ),
          },
        ]
      : []),
    {
      key: 'rm',
      header: 'Remove',
      headerHidden: true,
      shrink: true,
      className: 'v2-cfged-apps__rm',
      cell: (a) =>
        readOnly ? null : (
          <div className="v2-rowactions">
            <IconButton size="xs" label={`Remove ${nameOf(a)}`} onClick={() => onRemove(a.id)}>
              <IconClose />
            </IconButton>
          </div>
        ),
    },
  ];
  return (
    <>
      {controls ? (
        <div className="v2-cfged-appsbar">
          <SearchInput
            ref={searchRef}
            className="v2-cfged-appsbar__search"
            aria-label="Search assigned apps"
            placeholder="Search name or package"
            value={q}
            onChange={view(setQ, q)}
          />
          <Segmented<StateFilter>
            aria-label="On devices"
            value={filter}
            onChange={view(setFilter, filter)}
            options={[
              { value: 'all', label: 'All', count: apps.length },
              { value: 'install', label: 'Install', count: count('install') },
              { value: 'skip', label: 'Do not install', count: count('skip') },
              { value: 'remove', label: 'Remove', count: count('remove') },
            ]}
          />
          <LabelledSelect label="Sort" value={sort} onChange={(e) => view(setSort, sort)(e.target.value as SortKey)}>
            {(Object.keys(SORT_LABEL) as SortKey[]).map((k) => (
              <option key={k} value={k}>
                {SORT_LABEL[k]}
              </option>
            ))}
          </LabelledSelect>
          <span className="v2-visually-hidden" aria-live="polite">
            {filtering ? `Showing ${rows.length} of ${apps.length} apps` : ''}
          </span>
        </div>
      ) : null}
      {!ready && !error ? (
        <div className="v2-cfged-apps__loading">
          <SkeletonRows count={3} compact label="Loading the assigned apps" />
        </div>
      ) : (
        <Table<ConfigApp>
          aria-label="Assigned apps"
          className="v2-cfged-apps"
          columns={columns}
          rows={rows}
          rowKey={(a) => a.id}
          edge={0}
          rowPad={10}
          empty={
            apps.length === 0 ? (
              <EmptyState bare title="No apps yet">
                Added apps install on every device that uses this configuration.
              </EmptyState>
            ) : (
              <EmptyState
                bare
                icon={<IconSearch />}
                title="No apps match"
                action={
                  <Button size="sm" onClick={clear}>
                    Clear
                  </Button>
                }
              />
            )
          }
        />
      )}
    </>
  );
}

/**
 * A cell's control, with its column's header over it when the row stacks and the header row is hidden. The header is
 * hidden from screen readers: the control's name starts with it already, so it would be read twice.
 */
function StackedControl({ header, children }: { header: string; children: ReactNode }) {
  return (
    <div className="v2-cfged-apps__ctl">
      <span className="v2-cfged-apps__label" aria-hidden="true">
        {header}
      </span>
      {children}
    </div>
  );
}

type EditProps = Pick<AssignedAppsProps, 'readOnly' | 'onAction' | 'onKioskVisibility' | 'onRemove'>;

function AppCell({ app: a, details }: { app: ConfigApp; details?: ReactNode }) {
  const name = nameOf(a);
  return (
    <div className="v2-cfged-app">
      <AppTile name={name} size={32} />
      <div className="v2-cfged-app__text">
        <span className="v2-cfged-app__name">
          {name}
          {a.version ? <span className="v2-cfged-app__ver"> {a.version}</span> : null}
        </span>
        {a.pkg ? <span className="v2-cfged-app__pkg">{breakAfter(a.pkg, '.')}</span> : null}
        {details ? <div className="v2-cfged-app__details">{details}</div> : null}
      </div>
    </div>
  );
}

/** A row control's name: the column header the user sees, then the app (WCAG 2.5.3, the visible label first). */
function useControlName(column: string, a: ConfigApp) {
  return useIntl().formatMessage(text.control, { column, app: nameOf(a) });
}

function ActionCell({ app: a, column, readOnly, onAction }: { app: ConfigApp; column: string } & EditProps) {
  const intl = useIntl();
  const helpId = useId();
  const action = actionOf(a);
  return (
    <div className="v2-cfged-apps__actionbox">
      <Select
        size="sm"
        aria-label={useControlName(column, a)}
        aria-describedby={action === 2 ? helpId : undefined}
        value={action}
        disabled={readOnly}
        onChange={(e) => onAction(a.id, Number(e.target.value))}
      >
        <option value={1}>Install</option>
        <option value={2}>Remove</option>
        <option value={0}>Do not install</option>
      </Select>
      {action === 2 ? (
        <span id={helpId} className="v2-cfged-apps__remove-help">
          {intl.formatMessage(text.removeHelp)}
        </span>
      ) : null}
    </div>
  );
}

/**
 * Show in kiosk: whether this installed app appears and launches in kiosk mode. The box is named by its column; the
 * word beside it (Shown, Hidden, or why it can't be changed) is its description.
 */
function KioskCell({ app: a, column, readOnly, onKioskVisibility }: { app: ConfigApp; column: string } & EditProps) {
  const statusId = useId();
  const name = useControlName(column, a);
  const action = actionOf(a);
  const shown = a.showIcon !== false;
  const kioskText = action !== 1 ? (action === 2 ? 'Removed' : 'Not installed') : shown ? 'Shown' : 'Hidden';
  return (
    <Checkbox
      className={`v2-cfged-app__kiosk is-${action !== 1 ? 'off' : shown ? 'on' : 'hidden'}`}
      aria-label={name}
      aria-describedby={statusId}
      label={<span id={statusId}>{kioskText}</span>}
      checked={action === 1 && shown}
      disabled={readOnly || action !== 1}
      onChange={(e) => onKioskVisibility(a.id, e.target.checked)}
    />
  );
}
