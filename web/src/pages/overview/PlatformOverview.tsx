import { useEffect, useState } from 'react';
import { listServiceCustomers, type ServiceCustomer } from '../../api/serviceCustomers';
import { useSupervisor } from '../../data/useSupervisor';
import { paths } from '../../routes';
import { ButtonLink, Card, CardHeader, ErrorState, Grid, GridCell, KeyValueList, PageHeader, Skeleton } from '../../ui';

export function PlatformOverview() {
  const supervisor = useSupervisor();
  const [customers, setCustomers] = useState<ServiceCustomer[] | null>(null);
  const [error, setError] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    listServiceCustomers(controller.signal).then((rows) => {
      if (!controller.signal.aborted) {
        setCustomers(rows);
        setError(false);
      }
    }).catch(() => {
      if (!controller.signal.aborted) setError(true);
    });
    return () => controller.abort();
  }, [attempt]);

  const status = supervisor.status;
  const active = customers?.filter((customer) => customer.serviceStatus === 'active').length;
  const suspended = customers?.filter((customer) => customer.serviceStatus === 'suspended').length;
  const devices = customers?.reduce((total, customer) => total + customer.deviceCount, 0);
  const atLimit = customers?.filter((customer) =>
    (customer.deviceLimit > 0 && customer.deviceCount >= customer.deviceLimit)
    || (customer.userLimit > 0 && customer.userCount >= customer.userLimit),
  ).length;

  return (
    <>
      <PageHeader title="Overview" subtitle="Service Provider" />
      <Grid>
        <GridCell span={6}>
          <Card padding="rows">
            <CardHeader title="Customers" actions={<ButtonLink to={paths.customers} size="sm">Manage customers</ButtonLink>} />
            {error ? <ErrorState thing="customers" onRetry={() => setAttempt((count) => count + 1)} /> :
              <KeyValueList variant="rows" items={[
                { key: 'active', label: 'Active customers', value: active ?? <Skeleton width="2ch" /> },
                { key: 'suspended', label: 'Suspended customers', value: suspended ?? <Skeleton width="2ch" /> },
                { key: 'devices', label: 'Enrolled devices across customers', value: devices ?? <Skeleton width="2ch" /> },
                { key: 'limits', label: 'Customers at a device or user limit', value: atLimit ?? <Skeleton width="2ch" /> },
              ]} />}
          </Card>
        </GridCell>
        <GridCell span={6}>
          <Card padding="rows">
            <CardHeader title="Server" actions={<ButtonLink to={`${paths.settings}#updates`} size="sm">Server updates</ButtonLink>} />
            <KeyValueList variant="rows" items={[
              { key: 'api', label: 'Management API', value: customers ? 'Connected' : error ? 'Unavailable' : 'Checking…' },
              { key: 'version', label: 'Server version', value: status?.current ?? 'Unavailable' },
              { key: 'updates', label: 'Update status', value: !supervisor.loaded ? 'Checking…'
                : !supervisor.reachable || !status || status.error ? 'Unavailable'
                  : status.updateAvailable ? `Update available${status.latest ? ` · ${status.latest}` : ''}`
                    : status.verified ? 'Up to date' : 'Release status unverified' },
            ]} />
          </Card>
        </GridCell>
      </Grid>
    </>
  );
}
