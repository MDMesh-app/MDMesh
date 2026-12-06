import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { getSharedOperatingProfile, listServiceCustomers, type ServiceCustomer } from '../api/serviceCustomers';

const sharedMessages = defineMessages({
  useACustomerAccountTo: { id: "customers.access.useACustomerAccountTo", defaultMessage: "Use a customer account to manage configurations and devices in Service Provider mode." },
  couldnTLoadCustomers: { id: "customers.access.couldnTLoadCustomers", defaultMessage: "Couldn’t load customers." },
});

export function useTrustedCustomers(enabled: boolean) {
  const intl = useIntl();
  const [customers, setCustomers] = useState<ServiceCustomer[] | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    if (!enabled) return;
    let active = true;
    const load = async () => {
      try {
        const { profile } = await getSharedOperatingProfile();
        if (profile !== 'trusted-family') {
          if (active) setError(intl.formatMessage(sharedMessages.useACustomerAccountTo));
          return;
        }
        const accounts = await listServiceCustomers();
        if (active) setCustomers(accounts.filter((account) => account.serviceStatus === 'active')
          .sort((a, b) => a.name.localeCompare(b.name)));
      } catch {
        if (active) setError(intl.formatMessage(sharedMessages.couldnTLoadCustomers));
      }
    };
    void load();
    return () => { active = false; };
  }, [enabled, intl]);
  return { customers, error };
}
