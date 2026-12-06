import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { listServiceCustomers, type ServiceCustomer } from '../../api/serviceCustomers';
import { useSupervisor } from '../../data/useSupervisor';
import { paths } from '../../routes';
import { ButtonLink, Card, CardHeader, ErrorState, Grid, GridCell, KeyValueList, PageHeader, Skeleton } from '../../ui';

const sharedMessages = defineMessages({
  overview: { id: "overview.platform.overview", defaultMessage: "Overview" },
  serviceProvider: { id: "overview.platform.serviceProvider", defaultMessage: "Service Provider" },
  customers: { id: "overview.platform.customers", defaultMessage: "Customers" },
  manageCustomers: { id: "overview.platform.manageCustomers", defaultMessage: "Manage customers" },
  activeCustomers: { id: "overview.platform.activeCustomers", defaultMessage: "Active customers" },
  suspendedCustomers: { id: "overview.platform.suspendedCustomers", defaultMessage: "Suspended customers", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  enrolledDevicesAcrossCustomers: { id: "overview.platform.enrolledDevicesAcrossCustomers", defaultMessage: "Enrolled devices across customers" },
  customersAtADeviceOr: { id: "overview.platform.customersAtADeviceOr", defaultMessage: "Customers at a device or user limit" },
  server: { id: "overview.platform.server", defaultMessage: "Server" },
  serverUpdates: { id: "overview.platform.serverUpdates", defaultMessage: "Server updates" },
  managementApi: { id: "overview.platform.managementApi", defaultMessage: "Management API" },
  connected: { id: 'overview.platform.connected', defaultMessage: 'Connected' },
  unavailable: { id: 'overview.platform.unavailable', defaultMessage: 'Unavailable' },
  checking: { id: 'overview.platform.checking', defaultMessage: 'Checking…' },
  updateAvailable: { id: 'overview.platform.updateAvailable', defaultMessage: 'Update available' },
  serverVersion: { id: "overview.platform.serverVersion", defaultMessage: "Server version" },
  updateStatus: { id: "overview.platform.updateStatus", defaultMessage: "Update status" },
  upToDate: { id: "overview.platform.upToDate", defaultMessage: "Up to date" },
  releaseStatusUnverified: { id: "overview.platform.releaseStatusUnverified", defaultMessage: "Release status unverified" },
});

export function PlatformOverview() {
  const intl = useIntl();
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
  const checking = intl.formatMessage(sharedMessages.checking);
  const unavailable = intl.formatMessage(sharedMessages.unavailable);
  const active = customers?.filter((customer) => customer.serviceStatus === 'active').length;
  const suspended = customers?.filter((customer) => customer.serviceStatus === 'suspended').length;
  const devices = customers?.reduce((total, customer) => total + customer.deviceCount, 0);
  const atLimit = customers?.filter((customer) =>
    (customer.deviceLimit > 0 && customer.deviceCount >= customer.deviceLimit)
    || (customer.userLimit > 0 && customer.userCount >= customer.userLimit),
  ).length;

  return (
    <>
      <PageHeader title={intl.formatMessage(sharedMessages.overview)} subtitle={intl.formatMessage(sharedMessages.serviceProvider)} />
      <Grid>
        <GridCell span={6}>
          <Card padding="rows">
            <CardHeader title={intl.formatMessage(sharedMessages.customers)} actions={<ButtonLink to={paths.customers} size="sm">{intl.formatMessage(sharedMessages.manageCustomers)}</ButtonLink>} />
            {error ? <ErrorState thing="customers" onRetry={() => setAttempt((count) => count + 1)} /> :
              <KeyValueList variant="rows" items={[
                { key: 'active', label: intl.formatMessage(sharedMessages.activeCustomers), value: active ?? <Skeleton width="2ch" /> },
                { key: 'suspended', label: intl.formatMessage(sharedMessages.suspendedCustomers), value: suspended ?? <Skeleton width="2ch" /> },
                { key: 'devices', label: intl.formatMessage(sharedMessages.enrolledDevicesAcrossCustomers), value: devices ?? <Skeleton width="2ch" /> },
                { key: 'limits', label: intl.formatMessage(sharedMessages.customersAtADeviceOr), value: atLimit ?? <Skeleton width="2ch" /> },
              ]} />}
          </Card>
        </GridCell>
        <GridCell span={6}>
          <Card padding="rows">
            <CardHeader title={intl.formatMessage(sharedMessages.server)} actions={<ButtonLink to={`${paths.settings}#updates`} size="sm">{intl.formatMessage(sharedMessages.serverUpdates)}</ButtonLink>} />
            <KeyValueList variant="rows" items={[
              { key: 'api', label: intl.formatMessage(sharedMessages.managementApi), value: customers ? intl.formatMessage(sharedMessages.connected) : error ? unavailable : checking },
              { key: 'version', label: intl.formatMessage(sharedMessages.serverVersion), value: status?.current ?? unavailable },
              { key: 'updates', label: intl.formatMessage(sharedMessages.updateStatus), value: !supervisor.loaded ? checking
                : !supervisor.reachable || !status || status.error ? unavailable
                  : status.updateAvailable ? (status.latest
                    ? intl.formatMessage({ id: 'overview.platform.updateVersionAvailable', defaultMessage: 'Update available · {version}' }, { version: status.latest })
                    : intl.formatMessage(sharedMessages.updateAvailable))
                    : status.verified ? intl.formatMessage(sharedMessages.upToDate) : intl.formatMessage(sharedMessages.releaseStatusUnverified) },
            ]} />
          </Card>
        </GridCell>
      </Grid>
    </>
  );
}
