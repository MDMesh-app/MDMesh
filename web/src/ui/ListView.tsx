import type { ReactNode } from 'react';
import { defineMessages, useIntl } from 'react-intl';
import { useSearchParams } from 'react-router';
import { IconCards, IconTable } from './icons';
import { Segmented } from './Segmented';
import './ListView.css';

/** How a list page shows its rows: a table, or cards with every field. */
export type ListView = 'table' | 'cards';

/** A saved view, read field by field (data/useSavedView.ts): the table unless it says cards. */
export const parseListView = (raw: unknown): ListView => (raw === 'cards' ? 'cards' : 'table');

/**
 * The view a list page's user chose: the URL's `?view=` wins (so links keep working), then their saved choice.
 * Choosing saves it with `save` and puts it in the URL (cards only: the table is the default).
 */
export function useViewChoice(saved: ListView, save: (view: ListView) => void): [ListView, (view: ListView) => void] {
  const [params, setParams] = useSearchParams();
  const url = params.get('view');
  const choose = (v: ListView) => {
    save(v);
    setParams(
      (p) => {
        const next = new URLSearchParams(p);
        if (v === 'cards') next.set('view', 'cards');
        else next.delete('view');
        return next;
      },
      { replace: true },
    );
  };
  return [url === 'cards' || url === 'table' ? url : saved, choose];
}

const messages = defineMessages({
  view: { id: 'ui.listView.label', defaultMessage: 'View' },
  table: { id: 'ui.listView.table', defaultMessage: 'Table' },
  cards: { id: 'ui.listView.cards', defaultMessage: 'Cards' },
});

/** The Table / Cards switch in a list page's toolbar. */
export function ViewSwitch({ value, onChange }: { value: ListView; onChange: (view: ListView) => void }) {
  const intl = useIntl();
  return (
    <Segmented<ListView>
      aria-label={intl.formatMessage(messages.view)}
      value={value}
      onChange={onChange}
      options={[
        { value: 'table', label: intl.formatMessage(messages.table), icon: <IconTable /> },
        { value: 'cards', label: intl.formatMessage(messages.cards), icon: <IconCards /> },
      ]}
    />
  );
}

/** The cards view: a grid of `v2-listcard` items, as many 320 px columns as fit, in the page grid's gutter. */
export function CardList({ children, ...aria }: { children: ReactNode; 'aria-label': string; 'aria-busy'?: boolean }) {
  return (
    <ul className="v2-listcards" {...aria}>
      {children}
    </ul>
  );
}

export interface CardFact {
  key: string;
  label: ReactNode;
  value: ReactNode;
  className?: string;
}

/** A card's facts, label over value, two to a row on a sunken band that fills the rest of the card. */
export function CardFacts({ facts }: { facts: ReadonlyArray<CardFact> }) {
  return (
    <dl className="v2-listcard__facts">
      {facts.map((f) => (
        <div key={f.key}>
          <dt>{f.label}</dt>
          <dd className={f.className}>{f.value}</dd>
        </div>
      ))}
    </dl>
  );
}
