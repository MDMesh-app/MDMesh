import { useEffect, useState } from 'react';
import { getSharedOperatingProfile, listServiceCustomers, type ServiceCustomer } from '../api/serviceCustomers';

export function useTrustedCustomers(enabled: boolean) {
  const [customers, setCustomers] = useState<ServiceCustomer[] | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    if (!enabled) return;
    let active = true;
    const load = async () => {
      try {
        const { profile } = await getSharedOperatingProfile();
        if (profile !== 'trusted-family') {
          if (active) setError('Use a customer account to manage configurations and devices in Service Provider mode.');
          return;
        }
        const accounts = await listServiceCustomers();
        if (active) setCustomers(accounts.filter((account) => account.serviceStatus === 'active')
          .sort((a, b) => a.name.localeCompare(b.name)));
      } catch {
        if (active) setError('Couldn’t load customers.');
      }
    };
    void load();
    return () => { active = false; };
  }, [enabled]);
  return { customers, error };
}
