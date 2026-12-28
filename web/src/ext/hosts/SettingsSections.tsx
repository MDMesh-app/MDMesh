import { createElement, type ReactNode } from 'react';
import { Card, CardHeader } from '../../ui/Card';
import { ExtensionBoundary } from '../ExtensionBoundary';
import { sectionAnchor, type SlotEntry } from '../registry';
import type { SettingsSectionContribution } from '../types';
import { useContributions } from '../useContributions';

/**
 * One section in its boundary. A crash keeps the card, its anchor and its heading, with the callout inside; a core
 * section's card keeps core's card class too, so it looks like its neighbours.
 */
function SettingsSection({ entry }: { entry: SlotEntry<SettingsSectionContribution> }) {
  const anchorId = sectionAnchor(entry.extension, entry.contribution.id);
  const headingId = `${anchorId}-title`;
  return (
    <ExtensionBoundary
      entry={entry}
      frame={(callout) => (
        <Card id={anchorId} aria-labelledby={headingId} gap={12} className={entry.extension.core ? 'v2-settings-card' : undefined}>
          <CardHeader title={entry.contribution.title} titleId={headingId} />
          {callout}
        </Card>
      )}
    >
      {createElement(entry.contribution.component, { anchorId, headingId })}
    </ExtensionBoundary>
  );
}

/**
 * The Settings page's sections the role may see, core's and extensions' in order. `hiddenCoreSections` leaves out
 * core sections the page has no body for yet (Users & roles, until the server says the account administers users).
 */
export function useSettingsSections(hiddenCoreSections: readonly string[] = []): ReactNode {
  const entries = useContributions('settings.section').filter(
    (entry) => !entry.extension.core || !hiddenCoreSections.includes(entry.contribution.id),
  );
  return entries.map((entry) => <SettingsSection key={entry.key} entry={entry} />);
}
