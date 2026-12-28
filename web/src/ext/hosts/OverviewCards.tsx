import { createElement, type ReactNode } from 'react';
import { Grid, GridCell } from '../../ui/Grid';
import { ExtensionBoundary } from '../ExtensionBoundary';
import type { SlotEntry } from '../registry';
import type { OverviewCardContribution } from '../types';
import { useContributions } from '../useContributions';

type Entry = SlotEntry<OverviewCardContribution>;

/**
 * A stat tile's crash: the small inline mark, as a callout does not fit the stat grid, in a tile's own dt and dd,
 * the markup the grid's <dl> may hold (ui/Stats.tsx StatCell).
 */
const statFrame = (entry: Entry) => (mark: ReactNode) => (
  <div className="v2-stat">
    <dt className="v2-stat__label">{entry.extension.title}</dt>
    <dd className="v2-stat__value">{mark}</dd>
  </div>
);

/** A card in its boundary. */
function OverviewCard({ entry }: { entry: Entry }) {
  const stat = entry.contribution.placement === 'stat';
  return (
    <ExtensionBoundary entry={entry} fallback={stat ? 'inline' : 'callout'} frame={stat ? statFrame(entry) : undefined}>
      {createElement(entry.contribution.component)}
    </ExtensionBoundary>
  );
}

const statEntries = (entries: readonly Entry[], extensionsOnly: boolean) =>
  entries.filter((e) => e.contribution.placement === 'stat' && !(extensionsOnly && e.extension.core));

/**
 * The fleet summary's stat tiles the role may see, core's and extensions' in order. `extensionsOnly`: just the
 * extensions' (the first-run Overview has no fleet to sum up, but an extension's stat may be about something else).
 */
export function OverviewStats({ extensionsOnly = false }: { extensionsOnly?: boolean }) {
  return statEntries(useContributions('overview.card'), extensionsOnly).map((entry) => (
    <OverviewCard key={entry.key} entry={entry} />
  ));
}

/** Whether any extension contributes a stat tile the role may see. */
export function useHasExtensionStats(): boolean {
  return statEntries(useContributions('overview.card'), true).length > 0;
}

/**
 * The cards under the fleet summary, in paired rows of the Overview's 12-column grid (matching OverviewCardContribution):
 * each `main` card starts an 8-column row and any `aside` cards that follow it stack in that row's 4-column aside.
 * When a row's aside has no cards (or every card in it renders empty, like the Server card when no update is shown),
 * the main card expands across all 12 columns so no dead void appears on the right.
 */
export function OverviewRows() {
  const rows: Array<{ main: Entry | null; asides: Entry[] }> = [];
  for (const entry of useContributions('overview.card')) {
    if (entry.contribution.placement === 'main') {
      rows.push({ main: entry, asides: [] });
    } else if (entry.contribution.placement === 'aside') {
      if (rows.length === 0) rows.push({ main: null, asides: [entry] });
      else rows[rows.length - 1].asides.push(entry);
    }
  }
  return (
    <Grid>
      {rows.map((row, idx) => (
        <RowPair key={row.main?.key ?? `aside-${idx}`} row={row} />
      ))}
    </Grid>
  );
}

function RowPair({ row }: { row: { main: Entry | null; asides: Entry[] } }) {
  const hasAside = row.asides.length > 0;
  return (
    <>
      {row.main ? (
        <GridCell span={hasAside ? 8 : 12} className="v2-ov-main">
          <OverviewCard entry={row.main} />
        </GridCell>
      ) : null}
      {hasAside ? (
        <GridCell span={row.main ? 4 : 12} className="v2-ov-aside">
          {row.asides.map((entry) => (
            <OverviewCard key={entry.key} entry={entry} />
          ))}
        </GridCell>
      ) : null}
    </>
  );
}
