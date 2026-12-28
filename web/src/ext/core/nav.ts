import { defineMessages, type NoMessageValues } from 'react-intl';
import { paths } from '../../routes';
import {
  IconApps,
  IconConfigurations,
  IconDevices,
  IconEnroll,
  IconOverview,
  IconSettings,
  IconUsers,
} from '../../ui/icons';
import type { NavItemContribution } from '../types';
import { DeviceCountBadge } from './DeviceCountBadge';
import { ORDER } from './order';

export const CORE_NAV_MESSAGES = defineMessages<
  Record<'overview' | 'devices' | 'configurations' | 'apps' | 'enroll' | 'users' | 'settings', NoMessageValues>
>({
  overview: { id: 'nav.overview', defaultMessage: 'Overview' },
  devices: { id: 'nav.devices', defaultMessage: 'Devices' },
  configurations: { id: 'nav.configurations', defaultMessage: 'Configurations' },
  apps: { id: 'nav.apps', defaultMessage: 'Apps' },
  enroll: { id: 'nav.enroll', defaultMessage: 'Enroll' },
  users: { id: 'nav.users', defaultMessage: 'Users & roles' },
  settings: { id: 'nav.settings', defaultMessage: 'Settings' },
});

/** The sidebar. Who sees an item follows its page's permission (core/access.ts). */
export const CORE_NAV: readonly NavItemContribution[] = [
  {
    slot: 'nav.item',
    id: 'overview',
    order: ORDER.navItem.overview,
    label: CORE_NAV_MESSAGES.overview.defaultMessage as string,
    icon: IconOverview,
    to: paths.overview,
  },
  {
    slot: 'nav.item',
    id: 'devices',
    order: ORDER.navItem.devices,
    label: CORE_NAV_MESSAGES.devices.defaultMessage as string,
    icon: IconDevices,
    to: paths.devices,
    badge: DeviceCountBadge,
  },
  {
    slot: 'nav.item',
    id: 'configurations',
    order: ORDER.navItem.configurations,
    label: CORE_NAV_MESSAGES.configurations.defaultMessage as string,
    icon: IconConfigurations,
    to: paths.configurations,
  },
  {
    slot: 'nav.item',
    id: 'apps',
    order: ORDER.navItem.apps,
    label: CORE_NAV_MESSAGES.apps.defaultMessage as string,
    icon: IconApps,
    to: paths.apps,
  },
  {
    slot: 'nav.item',
    id: 'enroll',
    order: ORDER.navItem.enroll,
    label: CORE_NAV_MESSAGES.enroll.defaultMessage as string,
    icon: IconEnroll,
    to: paths.enroll,
  },
  {
    slot: 'nav.item',
    id: 'users',
    order: ORDER.navItem.users,
    label: CORE_NAV_MESSAGES.users.defaultMessage as string,
    icon: IconUsers,
    to: paths.users,
    group: 'admin',
  },
  {
    slot: 'nav.item',
    id: 'settings',
    order: ORDER.navItem.settings,
    label: CORE_NAV_MESSAGES.settings.defaultMessage as string,
    icon: IconSettings,
    to: paths.settings,
    group: 'admin',
  },
];
