import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { AGENT_VERSION_NONE } from '../api/devices';
import {
  buildFilterSuggestions,
  extractFilterTokens,
  splitTrailingFragment,
  type DeviceFilterState,
  type FilterFieldKey,
  type FilterLookups,
  type FilterSuggestion,
  type FilterSuggestionHint,
} from '../data/deviceFilters';
import type { Presence } from '../data/fleetHealth';
import {
  Button,
  DEVICE_KIND_LABEL,
  Field,
  IconCheck,
  IconChevronDown,
  IconClose,
  IconFilter,
  IconPlus,
  Popover,
  SearchInput,
  Select,
  cx,
} from '../ui';

const filterBarMessages = defineMessages<
  Record<
    | 'searchAria'
    | 'searchPlaceholder'
    | 'suggestionsLabel'
    | 'filterButton'
    | 'addFilter'
    | 'filtersDialog'
    | 'chooseField'
    | 'backToFields'
    | 'fieldConfig'
    | 'fieldGroup'
    | 'fieldAgent'
    | 'fieldAndroid'
    | 'fieldType'
    | 'fieldBattery'
    | 'fieldDup'
    | 'fieldStatus'
    | 'allConfigs'
    | 'allGroups'
    | 'allAgents'
    | 'allAndroid'
    | 'allTypes'
    | 'anyBattery'
    | 'unassigned'
    | 'notReported'
    | 'onlyDuplicates'
    | 'allDevices'
    | 'duplicatesYes'
    | 'statusOnline'
    | 'statusAttention'
    | 'statusOutsideSchedule'
    | 'statusOffline'
    | 'statusWiped'
    | 'sortLabel'
    | 'saveView'
    | 'clearAll'
    | 'activeFiltersLabel'
    | 'hintStatus'
    | 'hintConfig'
    | 'hintGroup'
    | 'hintAgent'
    | 'hintAndroid'
    | 'hintType'
    | 'hintBattery'
    | 'hintDup'
    | 'hintDupOnly',
    NoMessageValues
  > & {
    batteryUnder: { max: number };
    batteryUnderHint: { max: number };
    removeChip: { prefix: string; value: string };
    filterCountAria: { count: number };
  }
>({
  searchAria: { id: 'devices.filterBar.searchAria', defaultMessage: 'Search devices' },
  searchPlaceholder: {
    id: 'devices.filterBar.searchPlaceholder',
    defaultMessage: 'Search or filter (status:, config:)',
  },
  suggestionsLabel: { id: 'devices.filterBar.suggestionsLabel', defaultMessage: 'Filter suggestions' },
  filterButton: { id: 'devices.filterBar.filterButton', defaultMessage: 'Filter' },
  addFilter: { id: 'devices.filterBar.addFilter', defaultMessage: 'Add filter' },
  filtersDialog: { id: 'devices.filterBar.filtersDialog', defaultMessage: 'Filters' },
  chooseField: { id: 'devices.filterBar.chooseField', defaultMessage: 'Filter by' },
  backToFields: { id: 'devices.filterBar.backToFields', defaultMessage: 'All filter fields' },
  fieldStatus: { id: 'devices.filterBar.field.status', defaultMessage: 'Status' },
  fieldConfig: { id: 'devices.filterBar.field.config', defaultMessage: 'Configuration' },
  fieldGroup: { id: 'devices.filterBar.field.group', defaultMessage: 'Group' },
  fieldAgent: { id: 'devices.filterBar.field.agent', defaultMessage: 'Agent version' },
  fieldAndroid: { id: 'devices.filterBar.field.android', defaultMessage: 'Android' },
  fieldType: { id: 'devices.filterBar.field.type', defaultMessage: 'Type' },
  fieldBattery: { id: 'devices.filterBar.field.battery', defaultMessage: 'Battery' },
  fieldDup: { id: 'devices.filterBar.field.dup', defaultMessage: 'Duplicates' },
  allConfigs: { id: 'devices.filterBar.all.configs', defaultMessage: 'All configurations' },
  allGroups: { id: 'devices.filterBar.all.groups', defaultMessage: 'All groups' },
  allAgents: { id: 'devices.filterBar.all.agents', defaultMessage: 'All versions' },
  allAndroid: { id: 'devices.filterBar.all.android', defaultMessage: 'All versions' },
  allTypes: { id: 'devices.filterBar.all.types', defaultMessage: 'All types' },
  anyBattery: { id: 'devices.filterBar.all.battery', defaultMessage: 'Any level' },
  unassigned: { id: 'devices.filterBar.value.unassigned', defaultMessage: 'Unassigned' },
  notReported: { id: 'devices.filterBar.value.notReported', defaultMessage: 'Not reported' },
  onlyDuplicates: { id: 'devices.filterBar.value.onlyDuplicates', defaultMessage: 'Only duplicates' },
  allDevices: { id: 'devices.filterBar.value.allDevices', defaultMessage: 'All devices' },
  duplicatesYes: { id: 'devices.filterBar.value.dupYes', defaultMessage: 'Yes' },
  statusOnline: { id: 'devices.filterBar.status.online', defaultMessage: 'Online' },
  statusAttention: { id: 'devices.filterBar.status.attention', defaultMessage: 'Needs attention' },
  statusOutsideSchedule: { id: 'devices.filterBar.status.outsideSchedule', defaultMessage: 'Outside schedule' },
  statusOffline: { id: 'devices.filterBar.status.offline', defaultMessage: 'Offline' },
  statusWiped: { id: 'devices.filterBar.status.wiped', defaultMessage: 'Wiped' },
  batteryUnder: { id: 'devices.filterBar.value.batteryUnder', defaultMessage: '< {max}%' },
  batteryUnderHint: { id: 'devices.filterBar.hint.batteryUnder', defaultMessage: 'Under {max}%' },
  hintStatus: { id: 'devices.filterBar.hint.status', defaultMessage: 'online, offline, outsideSchedule, attention' },
  hintConfig: { id: 'devices.filterBar.hint.config', defaultMessage: 'configuration name' },
  hintGroup: { id: 'devices.filterBar.hint.group', defaultMessage: 'device group' },
  hintAgent: { id: 'devices.filterBar.hint.agent', defaultMessage: 'agent version' },
  hintAndroid: { id: 'devices.filterBar.hint.android', defaultMessage: 'Android version' },
  hintType: { id: 'devices.filterBar.hint.type', defaultMessage: 'kiosk, phone, tablet, scanner' },
  hintBattery: { id: 'devices.filterBar.hint.battery', defaultMessage: '<25' },
  hintDup: { id: 'devices.filterBar.hint.dup', defaultMessage: 'yes' },
  hintDupOnly: { id: 'devices.filterBar.hint.dupOnly', defaultMessage: 'Only duplicate hardware IDs' },
  sortLabel: { id: 'devices.filterBar.sort', defaultMessage: 'Sort' },
  saveView: { id: 'devices.filterBar.saveView', defaultMessage: 'Save view' },
  clearAll: { id: 'devices.filterBar.clearAll', defaultMessage: 'Clear all' },
  activeFiltersLabel: { id: 'devices.filterBar.activeFilters', defaultMessage: 'Active filters' },
  removeChip: { id: 'devices.filterBar.removeChip', defaultMessage: 'Remove filter {prefix}: {value}' },
  filterCountAria: { id: 'devices.filterBar.filterCountAria', defaultMessage: '{count} active' },
});

export interface ActiveChipItem {
  key: FilterFieldKey;
  prefix: string;
  valueLabel: string;
  onRemove: () => void;
}

export function DevicesTokenSearch({
  value,
  onChange,
  onCommitPatch,
  lookups,
}: {
  value: string;
  onChange: (next: string) => void;
  onCommitPatch: (patch: Partial<DeviceFilterState>, remainingText: string) => void;
  lookups: FilterLookups;
}) {
  const intl = useIntl();
  const listId = useId();
  const [focused, setFocused] = useState(false);
  const [activeIdx, setActiveIdx] = useState(0);
  const inputRef = useRef<HTMLInputElement>(null);

  const statusLabels: Record<Presence, string> = useMemo(
    () => ({
      online: intl.formatMessage(filterBarMessages.statusOnline),
      attention: intl.formatMessage(filterBarMessages.statusAttention),
      outsideSchedule: intl.formatMessage(filterBarMessages.statusOutsideSchedule),
      offline: intl.formatMessage(filterBarMessages.statusOffline),
      wiped: intl.formatMessage(filterBarMessages.statusWiped),
    }),
    [intl],
  );

  const suggestions = useMemo(
    () =>
      buildFilterSuggestions(value, lookups, {
        statusLabels,
        typeLabels: DEVICE_KIND_LABEL,
        unassigned: intl.formatMessage(filterBarMessages.unassigned),
        notReported: intl.formatMessage(filterBarMessages.notReported),
      }),
    [value, lookups, statusLabels, intl],
  );

  useEffect(() => {
    setActiveIdx(0);
  }, [suggestions.length, value]);

  const applySuggestion = (s: FilterSuggestion) => {
    const { before } = splitTrailingFragment(value);
    if (s.kind === 'field' && s.insertPrefix) {
      onChange(`${before}${s.insertPrefix}`);
      inputRef.current?.focus();
      return;
    }
    if (s.kind === 'value' && s.patch) {
      const parsedBefore = extractFilterTokens(before, lookups);
      onCommitPatch({ ...parsedBefore.patch, ...s.patch }, parsedBefore.remainingText);
      inputRef.current?.focus();
    }
  };

  const formatHint = (hint?: FilterSuggestionHint): string | null => {
    if (!hint) return null;
    switch (hint.kind) {
      case 'field':
        return intl.formatMessage(
          {
            status: filterBarMessages.hintStatus,
            config: filterBarMessages.hintConfig,
            group: filterBarMessages.hintGroup,
            agent: filterBarMessages.hintAgent,
            android: filterBarMessages.hintAndroid,
            type: filterBarMessages.hintType,
            battery: filterBarMessages.hintBattery,
            dup: filterBarMessages.hintDup,
          }[hint.field],
        );
      case 'status':
        return statusLabels[hint.status];
      case 'type':
        return DEVICE_KIND_LABEL[hint.deviceType];
      case 'unassigned':
        return intl.formatMessage(filterBarMessages.unassigned);
      case 'notReported':
        return intl.formatMessage(filterBarMessages.notReported);
      case 'batteryUnder':
        return intl.formatMessage(filterBarMessages.batteryUnderHint, { max: hint.max });
      case 'dupOnly':
        return intl.formatMessage(filterBarMessages.hintDupOnly);
    }
  };

  const showList = focused && suggestions.length > 0;

  return (
    <div
      className="v2-devices-search"
      onKeyDown={(e) => {
        if (e.key === 'ArrowDown' && showList) {
          e.preventDefault();
          setActiveIdx((i) => (i + 1) % suggestions.length);
        } else if (e.key === 'ArrowUp' && showList) {
          e.preventDefault();
          setActiveIdx((i) => (i - 1 + suggestions.length) % suggestions.length);
        } else if (e.key === 'Escape' && showList) {
          e.preventDefault();
          setFocused(false);
        } else if (e.key === 'Enter') {
          const parsed = extractFilterTokens(value, lookups);
          if (showList && suggestions[activeIdx]) {
            const chosen = suggestions[activeIdx];
            if (chosen.kind === 'value' || parsed.matchedCount === 0) {
              e.preventDefault();
              applySuggestion(chosen);
              return;
            }
          }
          if (parsed.matchedCount > 0) {
            e.preventDefault();
            onCommitPatch(parsed.patch, parsed.remainingText);
          }
        }
      }}
    >
      <SearchInput
        ref={inputRef}
        aria-label={intl.formatMessage(filterBarMessages.searchAria)}
        placeholder={intl.formatMessage(filterBarMessages.searchPlaceholder)}
        value={value}
        onChange={onChange}
        onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)}
        aria-expanded={showList || undefined}
        aria-controls={showList ? listId : undefined}
        aria-autocomplete="list"
      />
      {showList ? (
        <ul
          id={listId}
          role="listbox"
          aria-label={intl.formatMessage(filterBarMessages.suggestionsLabel)}
          className="v2-devices-suggest"
        >
          {suggestions.map((s, idx) => {
            const hintText = formatHint(s.hint);
            return (
              <li
                key={s.id}
                role="option"
                aria-selected={idx === activeIdx}
                className={cx('v2-devices-suggest__item', idx === activeIdx && 'is-active')}
                onMouseDown={(e) => {
                  e.preventDefault();
                  applySuggestion(s);
                }}
                onMouseEnter={() => setActiveIdx(idx)}
              >
                <span className="v2-devices-suggest__tok v2-mono">{s.token}</span>
                {hintText ? <span className="v2-devices-suggest__hint">{hintText}</span> : null}
              </li>
            );
          })}
        </ul>
      ) : null}
    </div>
  );
}

type PickableField = 'config' | 'group' | 'agent' | 'android' | 'type' | 'battery' | 'dup';

export function AddFilterPopover({
  open,
  onOpenChange,
  filters,
  lookups,
  onUpdate,
  sortValue,
  sortOptions,
  onSortChange,
  badgeCount,
  ariaSummary,
  triggerVariant = 'toolbar',
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  filters: DeviceFilterState;
  lookups: FilterLookups;
  onUpdate: (patch: Partial<DeviceFilterState>) => void;
  sortValue: string;
  sortOptions: ReadonlyArray<{ value: string; label: string }>;
  onSortChange: (value: string) => void;
  badgeCount: number;
  ariaSummary: string[];
  triggerVariant?: 'toolbar' | 'chip';
}) {
  const intl = useIntl();
  const [step, setStep] = useState<PickableField | null>(null);

  useEffect(() => {
    if (!open) setStep(null);
  }, [open]);

  const configLabel =
    filters.config === 'all'
      ? null
      : filters.config === 'none'
        ? intl.formatMessage(filterBarMessages.unassigned)
        : (lookups.configs.find((c) => c.id === filters.config)?.name ?? `#${filters.config}`);
  const groupLabel =
    filters.group === 'all'
      ? null
      : (lookups.groups.find((g) => g.id === filters.group)?.name ?? `#${filters.group}`);
  const agentLabel =
    filters.agent === 'all'
      ? null
      : filters.agent === AGENT_VERSION_NONE
        ? intl.formatMessage(filterBarMessages.notReported)
        : filters.agent;
  const androidLabel = filters.android === 'all' ? null : filters.android;
  const typeLabel = filters.type === 'all' ? null : DEVICE_KIND_LABEL[filters.type];
  const batteryLabel =
    filters.batteryMax != null ? intl.formatMessage(filterBarMessages.batteryUnder, { max: filters.batteryMax }) : null;
  const dupLabel = filters.dup ? intl.formatMessage(filterBarMessages.duplicatesYes) : null;

  const fields: Array<{ key: PickableField; label: string; active: string | null }> = [
    { key: 'config', label: intl.formatMessage(filterBarMessages.fieldConfig), active: configLabel },
    ...(lookups.groups.length > 0 || filters.group !== 'all'
      ? [{ key: 'group' as const, label: intl.formatMessage(filterBarMessages.fieldGroup), active: groupLabel }]
      : []),
    { key: 'agent', label: intl.formatMessage(filterBarMessages.fieldAgent), active: agentLabel },
    { key: 'android', label: intl.formatMessage(filterBarMessages.fieldAndroid), active: androidLabel },
    { key: 'type', label: intl.formatMessage(filterBarMessages.fieldType), active: typeLabel },
    { key: 'battery', label: intl.formatMessage(filterBarMessages.fieldBattery), active: batteryLabel },
    ...(lookups.hasDuplicates || filters.dup
      ? [{ key: 'dup' as const, label: intl.formatMessage(filterBarMessages.fieldDup), active: dupLabel }]
      : []),
  ];

  const pick = (patch: Partial<DeviceFilterState>) => {
    onUpdate(patch);
    onOpenChange(false);
  };

  const renderOptions = (field: PickableField) => {
    type Opt = { value: string; label: string; selected: boolean; onSelect: () => void };
    let options: Opt[] = [];
    let heading = '';

    if (field === 'config') {
      heading = intl.formatMessage(filterBarMessages.fieldConfig);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allConfigs),
          selected: filters.config === 'all',
          onSelect: () => pick({ config: 'all' }),
        },
        ...lookups.configs.map((c) => ({
          value: c.id,
          label: c.name,
          selected: filters.config === c.id,
          onSelect: () => pick({ config: c.id }),
        })),
        ...(lookups.hasUnassignedConfig || filters.config === 'none'
          ? [
              {
                value: 'none',
                label: intl.formatMessage(filterBarMessages.unassigned),
                selected: filters.config === 'none',
                onSelect: () => pick({ config: 'none' }),
              },
            ]
          : []),
      ];
    } else if (field === 'group') {
      heading = intl.formatMessage(filterBarMessages.fieldGroup);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allGroups),
          selected: filters.group === 'all',
          onSelect: () => pick({ group: 'all' }),
        },
        ...lookups.groups.map((g) => ({
          value: g.id,
          label: g.name,
          selected: filters.group === g.id,
          onSelect: () => pick({ group: g.id }),
        })),
      ];
    } else if (field === 'agent') {
      heading = intl.formatMessage(filterBarMessages.fieldAgent);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allAgents),
          selected: filters.agent === 'all',
          onSelect: () => pick({ agent: 'all' }),
        },
        ...lookups.agentVersions.map((v) => ({
          value: v,
          label: v,
          selected: filters.agent === v,
          onSelect: () => pick({ agent: v }),
        })),
        {
          value: AGENT_VERSION_NONE,
          label: intl.formatMessage(filterBarMessages.notReported),
          selected: filters.agent === AGENT_VERSION_NONE,
          onSelect: () => pick({ agent: AGENT_VERSION_NONE }),
        },
      ];
    } else if (field === 'android') {
      heading = intl.formatMessage(filterBarMessages.fieldAndroid);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allAndroid),
          selected: filters.android === 'all',
          onSelect: () => pick({ android: 'all' }),
        },
        ...lookups.androidVersions.map((v) => ({
          value: v,
          label: v,
          selected: filters.android === v,
          onSelect: () => pick({ android: v }),
        })),
      ];
    } else if (field === 'type') {
      heading = intl.formatMessage(filterBarMessages.fieldType);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allTypes),
          selected: filters.type === 'all',
          onSelect: () => pick({ type: 'all' }),
        },
        ...lookups.types.map((t) => ({
          value: t,
          label: DEVICE_KIND_LABEL[t],
          selected: filters.type === t,
          onSelect: () => pick({ type: t }),
        })),
      ];
    } else if (field === 'battery') {
      heading = intl.formatMessage(filterBarMessages.fieldBattery);
      options = [
        {
          value: 'any',
          label: intl.formatMessage(filterBarMessages.anyBattery),
          selected: filters.batteryMax === null,
          onSelect: () => pick({ batteryMax: null }),
        },
        ...[15, 25, 50].map((max) => ({
          value: String(max),
          label: intl.formatMessage(filterBarMessages.batteryUnder, { max }),
          selected: filters.batteryMax === max,
          onSelect: () => pick({ batteryMax: max }),
        })),
      ];
    } else {
      heading = intl.formatMessage(filterBarMessages.fieldDup);
      options = [
        {
          value: 'all',
          label: intl.formatMessage(filterBarMessages.allDevices),
          selected: !filters.dup,
          onSelect: () => pick({ dup: false }),
        },
        {
          value: 'dup',
          label: intl.formatMessage(filterBarMessages.onlyDuplicates),
          selected: filters.dup,
          onSelect: () => pick({ dup: true }),
        },
      ];
    }

    return (
      <div className="v2-fpop__step">
        <div className="v2-fpop__backrow">
          <button
            type="button"
            className="v2-fpop__back"
            aria-label={intl.formatMessage(filterBarMessages.backToFields)}
            onClick={() => setStep(null)}
          >
            <IconChevronDown size={12} className="v2-fpop__rot-left" />
            <span>{heading}</span>
          </button>
        </div>
        <ul className="v2-fpop__list" role="listbox" aria-label={heading}>
          {options.map((opt) => (
            <li key={opt.value} role="option" aria-selected={opt.selected}>
              <button
                type="button"
                className={cx('v2-fpop__opt', opt.selected && 'is-selected')}
                onClick={opt.onSelect}
              >
                <span className="v2-fpop__check" aria-hidden="true">
                  {opt.selected ? <IconCheck size={13} /> : null}
                </span>
                <span className="v2-fpop__optlabel">{opt.label}</span>
              </button>
            </li>
          ))}
        </ul>
      </div>
    );
  };

  const trigger =
    triggerVariant === 'chip' ? (
      <Button size="sm" variant="ghost" icon={<IconPlus size={13} />}>
        {intl.formatMessage(filterBarMessages.filterButton)}
      </Button>
    ) : (
      <Button
        icon={<IconFilter />}
        aria-label={[intl.formatMessage(filterBarMessages.filterButton), ...ariaSummary].join(', ')}
      >
        {intl.formatMessage(filterBarMessages.filterButton)}
        {badgeCount ? <span className="v2-devices-filtercount">{badgeCount}</span> : null}
      </Button>
    );

  return (
    <Popover
      label={intl.formatMessage(filterBarMessages.filtersDialog)}
      align="start"
      open={open}
      onOpenChange={onOpenChange}
      trigger={trigger}
    >
      <div className="v2-fpop">
        {step ? (
          renderOptions(step)
        ) : (
          <>
            <span className="v2-eyebrow">{intl.formatMessage(filterBarMessages.chooseField)}</span>
            <ul className="v2-fpop__list">
              {fields.map((f) => (
                <li key={f.key}>
                  <button type="button" className="v2-fpop__field" onClick={() => setStep(f.key)}>
                    <span className="v2-fpop__fieldname">{f.label}</span>
                    <span className="v2-fpop__fieldmeta">
                      {f.active ? <span className="v2-fpop__fieldval">{f.active}</span> : null}
                      <IconChevronDown size={12} className="v2-fpop__rot-right" />
                    </span>
                  </button>
                </li>
              ))}
            </ul>
            <div className="v2-fpop__sort">
              <Field label={intl.formatMessage(filterBarMessages.sortLabel)}>
                <Select value={sortValue} onChange={(e) => onSortChange(e.target.value)}>
                  {sortOptions.map((o) => (
                    <option key={o.value} value={o.value}>
                      {o.label}
                    </option>
                  ))}
                </Select>
              </Field>
            </div>
          </>
        )}
      </div>
    </Popover>
  );
}

export function ActiveFilterStrip({
  chips,
  onAddFilter,
  onSaveView,
  onClearAll,
}: {
  chips: readonly ActiveChipItem[];
  onAddFilter: () => void;
  onSaveView: () => void;
  onClearAll: () => void;
}) {
  const intl = useIntl();
  if (chips.length === 0) return null;

  return (
    <div
      className="v2-fstrip"
      role="region"
      aria-label={intl.formatMessage(filterBarMessages.activeFiltersLabel)}
    >
      {chips.map((c) => (
        <span key={c.key} className="v2-fchip">
          <span className="v2-fchip__key">{c.prefix}:</span>
          <span className="v2-fchip__val">{c.valueLabel}</span>
          <button
            type="button"
            className="v2-fchip__rm"
            aria-label={intl.formatMessage(filterBarMessages.removeChip, { prefix: c.prefix, value: c.valueLabel })}
            onClick={c.onRemove}
          >
            <IconClose size={11} />
          </button>
        </span>
      ))}
      <div className="v2-fstrip__actions">
        <Button size="sm" variant="ghost" icon={<IconPlus size={13} />} onClick={onAddFilter}>
          {intl.formatMessage(filterBarMessages.filterButton)}
        </Button>
        <Button size="sm" variant="ghost" onClick={onSaveView}>
          {intl.formatMessage(filterBarMessages.saveView)}
        </Button>
        <Button size="sm" variant="ghost" onClick={onClearAll}>
          {intl.formatMessage(filterBarMessages.clearAll)}
        </Button>
      </div>
    </div>
  );
}
