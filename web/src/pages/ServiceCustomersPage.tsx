import { defineMessages, useIntl } from 'react-intl';
import { useEffect, useState } from 'react';
import { createServiceCustomer, deleteServiceCustomer, exportServiceCustomer, listServiceCustomers, resumeServiceCustomer, suspendServiceCustomer, updateServiceCustomerLimits, type CreateServiceCustomer, type ServiceCustomer, type ServiceCustomerLimits } from '../api/serviceCustomers';
import { managementError } from '../api/users';
import { Badge, Button, Callout, Card, EmptyState, Field, Grid, GridCell, Input, MetaGrid, Modal, PasswordInput, SkeletonRows, Textarea } from '../ui';
import { PageHeader } from '../ui/PageHeader';
import './ServiceCustomersPage.css';

const sharedMessages = defineMessages({
  unlimited: { id: 'customers.management.unlimited', defaultMessage: 'Unlimited' },
  customers: { id: "customers.management.customers", defaultMessage: "Customers" },
  isolatedSharedInstallTenantsCustomer: { id: "customers.management.isolatedSharedInstallTenantsCustomer", defaultMessage: "Isolated Shared-install tenants. Customer administrators manage their own users, devices, configurations, and data." },
  createCustomer: { id: "customers.management.createCustomer", defaultMessage: "Create customer" },
  loadingCustomers: { id: "customers.management.loadingCustomers", defaultMessage: "Loading customers…" },
  noCustomersYet: { id: "customers.management.noCustomersYet", defaultMessage: "No customers yet" },
  createAnIsolatedCustomerTenant: { id: "customers.management.createAnIsolatedCustomerTenant", defaultMessage: "Create an isolated customer tenant when they are ready to manage devices." },
  createsAnIsolatedTenantAdministrator: { id: "customers.management.createsAnIsolatedTenantAdministrator", defaultMessage: "Creates an isolated tenant administrator, initial configuration, and empty device group." },
  cancel: { id: "customers.management.cancel", defaultMessage: "Cancel" },
  creating: { id: "customers.management.creating", defaultMessage: "Creating…" },
  customerName: { id: "customers.management.customerName", defaultMessage: "Customer name" },
  administratorName: { id: "customers.management.administratorName", defaultMessage: "Administrator name" },
  administratorEmail: { id: "customers.management.administratorEmail", defaultMessage: "Administrator email" },
  description: { id: "customers.management.description", defaultMessage: "Description" },
  optionalInternalNote: { id: "customers.management.optionalInternalNote", defaultMessage: "Optional internal note." },
  yourCurrentPassword: { id: "customers.management.yourCurrentPassword", defaultMessage: "Your current password" },
  requiredBeforeATenantCan: { id: "customers.management.requiredBeforeATenantCan", defaultMessage: "Required before a tenant can be created." },
  saveTheInitialCredential: { id: "customers.management.saveTheInitialCredential", defaultMessage: "Save the initial credential" },
  giveThisCredentialToThe: { id: "customers.management.giveThisCredentialToThe", defaultMessage: "Give this credential to the customer securely. They must set a new password at their first sign-in; it will not be shown again." },
  iSavedIt: { id: "customers.management.iSavedIt", defaultMessage: "I saved it" },
  generatedLoginAndTemporaryPassword: { id: "customers.management.generatedLoginAndTemporaryPassword", defaultMessage: "Generated login and temporary password" },
  suspendedTenantAdministratorsCannotSign: { id: "customers.management.suspendedTenantAdministratorsCannotSign", defaultMessage: "Suspended tenant administrators cannot sign in. Existing enrolled devices retain their last configuration.", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  restoresTheTenantAdministratorS: { id: "customers.management.restoresTheTenantAdministratorS", defaultMessage: "Restores the tenant administrator’s ability to sign in." },
  saving: { id: "customers.management.saving", defaultMessage: "Saving…" },
  suspendCustomer: { id: "customers.management.suspendCustomer", defaultMessage: "Suspend customer", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  resumeCustomer: { id: "customers.management.resumeCustomer", defaultMessage: "Resume customer" },
  thisPermanentlyRemovesTheTenant: { id: "customers.management.thisPermanentlyRemovesTheTenant", defaultMessage: "This permanently removes the tenant, its users, configurations, groups, and enrolled device records. Export first if you need a record." },
  terminating: { id: "customers.management.terminating", defaultMessage: "Terminating…" },
  terminateCustomer: { id: "customers.management.terminateCustomer", defaultMessage: "Terminate customer", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  requiredToConfirmThisIrreversible: { id: "customers.management.requiredToConfirmThisIrreversible", defaultMessage: "Required to confirm this irreversible lifecycle operation." },
  zeroMeansUnlimitedLimitsAre: { id: "customers.management.zeroMeansUnlimitedLimitsAre", defaultMessage: "Zero means unlimited. Limits are enforced by the server; customers can see their usage but cannot change this plan." },
  saveLimits: { id: "customers.management.saveLimits", defaultMessage: "Save limits" },
  devices: { id: "customers.management.devices", defaultMessage: "Devices" },
  users: { id: "customers.management.users", defaultMessage: "Users" },
  personalApps: { id: "customers.management.personalApps", defaultMessage: "Personal apps" },
  storageMib: { id: "customers.management.storageMib", defaultMessage: "Storage (MiB)" },
  suspended: { id: "customers.management.suspended", defaultMessage: "Suspended", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  active: { id: "customers.management.active", defaultMessage: "Active" },
  storage: { id: "customers.management.storage", defaultMessage: "Storage" },
  administrator: { id: "customers.management.administrator", defaultMessage: "Administrator" },
  plan: { id: "customers.management.plan", defaultMessage: "Plan" },
  resume: { id: "customers.management.resume", defaultMessage: "Resume" },
  suspend: { id: "customers.management.suspend", defaultMessage: "Suspend", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
  export: { id: "customers.management.export", defaultMessage: "Export" },
  terminate: { id: "customers.management.terminate", defaultMessage: "Terminate", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." },
});

type LifecycleAction = { customer: ServiceCustomer; operation: 'suspend' | 'resume' } | null;
const EMPTY_CREATE: CreateServiceCustomer = { name: '', description: '', email: '', administratorName: '', oldPassword: '' };

/** Superadmin-only Service Mode tenant administration. Deliberately no tenant impersonation affordance. */
export function ServiceCustomersPage() {
  const intl = useIntl();
  const [customers, setCustomers] = useState<ServiceCustomer[]>([]);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [create, setCreate] = useState<CreateServiceCustomer>(EMPTY_CREATE);
  const [createError, setCreateError] = useState('');
  const [actionError, setActionError] = useState('');
  const [credential, setCredential] = useState<string | null>(null);
  const [lifecycle, setLifecycle] = useState<LifecycleAction>(null);
  const [lifecyclePassword, setLifecyclePassword] = useState('');
  const [terminating, setTerminating] = useState<ServiceCustomer | null>(null);
  const [terminationPassword, setTerminationPassword] = useState('');
  const [planCustomer, setPlanCustomer] = useState<ServiceCustomer | null>(null);
  const [plan, setPlan] = useState<ServiceCustomerLimits>({ deviceLimit: 0, userLimit: 0, applicationLimit: 0, sizeLimit: 0, oldPassword: '' });
  const load = () => { setLoading(true); setError(''); void listServiceCustomers().then(setCustomers).catch((e: Error) => setError(e.message)).finally(() => setLoading(false)); };
  useEffect(load, []);
  const openCreate = () => { setCreateError(''); setCreateOpen(true); };
  const closeCreate = () => { if (!busy) { setCreateOpen(false); setCreate(EMPTY_CREATE); setCreateError(''); } };
  const submitCreate = async () => {
    if (busy || !create.name.trim() || !create.email.trim() || !create.administratorName.trim() || !create.oldPassword) return;
    setBusy(true); setCreateError('');
    try { setCredential(await createServiceCustomer({ ...create, name: create.name.trim(), email: create.email.trim(), administratorName: create.administratorName.trim() })); setCreateOpen(false); setCreate(EMPTY_CREATE); load(); }
    catch (e) { setCreateError((e as Error).message); } finally { setBusy(false); }
  };
  const closeLifecycle = () => { if (!busy) { setLifecycle(null); setLifecyclePassword(''); } };
  const submitLifecycle = async () => {
    if (!lifecycle || busy || !lifecyclePassword) return;
    setBusy(true); setActionError('');
    try { if (lifecycle.operation === 'suspend') await suspendServiceCustomer(lifecycle.customer.id, lifecyclePassword); else await resumeServiceCustomer(lifecycle.customer.id, lifecyclePassword); setLifecycle(null); setLifecyclePassword(''); load(); }
    catch (e) { setActionError(managementError(e)); } finally { setBusy(false); }
  };
  const exportTenant = async (customer: ServiceCustomer) => {
    setError('');
    try { const json = JSON.stringify(await exportServiceCustomer(customer.id), null, 2); const url = URL.createObjectURL(new Blob([json], { type: 'application/json' })); const link = document.createElement('a'); link.href = url; link.download = `${customer.name.replace(/[^a-z0-9]+/gi, '-').replace(/(^-|-$)/g, '') || 'customer'}-export.json`; link.click(); URL.revokeObjectURL(url); }
    catch (e) { setError((e as Error).message); }
  };
  const closeTermination = () => { if (!busy) { setTerminating(null); setTerminationPassword(''); } };
  const submitTermination = async () => {
    if (!terminating || busy || !terminationPassword) return;
    setBusy(true); setActionError('');
    try { await deleteServiceCustomer(terminating.id, terminationPassword, true); setTerminating(null); setTerminationPassword(''); load(); }
    catch (e) { setActionError(managementError(e)); } finally { setBusy(false); }
  };
  const openPlan = (customer: ServiceCustomer) => { setActionError(''); setPlanCustomer(customer); setPlan({ deviceLimit: customer.deviceLimit, userLimit: customer.userLimit, applicationLimit: customer.applicationLimit, sizeLimit: customer.sizeLimit, oldPassword: '' }); };
  const submitPlan = async () => {
    if (!planCustomer || busy || !plan.oldPassword) return;
    setBusy(true); setActionError('');
    try { await updateServiceCustomerLimits(planCustomer.id, plan); setPlanCustomer(null); setPlan({ ...plan, oldPassword: '' }); load(); }
    catch (e) { setActionError(managementError(e)); } finally { setBusy(false); }
  };
  return <>
    <PageHeader title={intl.formatMessage(sharedMessages.customers)} subtitle={intl.formatMessage(sharedMessages.isolatedSharedInstallTenantsCustomer)} subtitleMaxCh={72} actions={<Button variant="primary" size="lg" onClick={openCreate}>{intl.formatMessage(sharedMessages.createCustomer)}</Button>} />
    {error ? <Callout tone="alert" role="alert">{error}</Callout> : null}
    {loading ? <Card padding="none" clip aria-busy="true"><SkeletonRows count={3} label={intl.formatMessage(sharedMessages.loadingCustomers)} /></Card> : null}
    {!loading && customers.length === 0 ? <Card><EmptyState title={intl.formatMessage(sharedMessages.noCustomersYet)} action={<Button variant="primary" onClick={openCreate}>{intl.formatMessage(sharedMessages.createCustomer)}</Button>}>{intl.formatMessage(sharedMessages.createAnIsolatedCustomerTenant)}</EmptyState></Card> : null}
    {!loading && customers.length > 0 ? <Grid as="ul" stretch aria-label={intl.formatMessage(sharedMessages.customers)} className="v2-service-customers__grid">{customers.map((customer) => <GridCell as="li" span={4} key={customer.id}><CustomerCard customer={customer} onPlan={() => openPlan(customer)} onLifecycle={() => { setActionError(''); setLifecycle({ customer, operation: customer.serviceStatus === 'suspended' ? 'resume' : 'suspend' }); }} onExport={() => void exportTenant(customer)} onTerminate={() => { setActionError(''); setTerminating(customer); }} /></GridCell>)}</Grid> : null}
    <Modal open={createOpen} onClose={closeCreate} title={intl.formatMessage(sharedMessages.createCustomer)} description={intl.formatMessage(sharedMessages.createsAnIsolatedTenantAdministrator)} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeCreate}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" disabled={busy || !create.name.trim() || !create.email.trim() || !create.administratorName.trim() || !create.oldPassword} onClick={() => void submitCreate()}>{busy ? intl.formatMessage(sharedMessages.creating) : intl.formatMessage(sharedMessages.createCustomer)}</Button></>}>
      {createError ? <Callout tone="alert" role="alert">{createError}</Callout> : null}
      <Field label={intl.formatMessage(sharedMessages.customerName)}><Input value={create.name} autoComplete="organization" onChange={(e) => setCreate({ ...create, name: e.target.value })} /></Field><Field label={intl.formatMessage(sharedMessages.administratorName)}><Input value={create.administratorName} autoComplete="name" onChange={(e) => setCreate({ ...create, administratorName: e.target.value })} /></Field><Field label={intl.formatMessage(sharedMessages.administratorEmail)}><Input type="email" value={create.email} autoComplete="email" onChange={(e) => setCreate({ ...create, email: e.target.value })} /></Field><Field label={intl.formatMessage(sharedMessages.description)} help={intl.formatMessage(sharedMessages.optionalInternalNote)}><Textarea value={create.description ?? ''} onChange={(e) => setCreate({ ...create, description: e.target.value })} /></Field><Field label={intl.formatMessage(sharedMessages.yourCurrentPassword)} help={intl.formatMessage(sharedMessages.requiredBeforeATenantCan)}><PasswordInput value={create.oldPassword} autoComplete="current-password" onChange={(e) => setCreate({ ...create, oldPassword: e.target.value })} /></Field>
    </Modal>
    <Modal open={credential !== null} onClose={() => setCredential(null)} title={intl.formatMessage(sharedMessages.saveTheInitialCredential)} description={intl.formatMessage(sharedMessages.giveThisCredentialToThe)} dismissOnBackdrop={false} footer={<Button size="lg" onClick={() => setCredential(null)}>{intl.formatMessage(sharedMessages.iSavedIt)}</Button>}><Field label={intl.formatMessage(sharedMessages.generatedLoginAndTemporaryPassword)}><Input readOnly value={credential ?? ''} onFocus={(e) => e.currentTarget.select()} /></Field></Modal>
    <Modal open={lifecycle !== null} onClose={closeLifecycle} title={lifecycle?.operation === 'suspend'
            ? intl.formatMessage({ id: "customers.management.suspendName", defaultMessage: "Suspend {name}?", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." }, { name: lifecycle.customer.name })
            : intl.formatMessage({ id: "customers.management.resumeName", defaultMessage: "Resume {name}?" }, { name: lifecycle?.customer.name ?? '' })} description={lifecycle?.operation === 'suspend' ? intl.formatMessage(sharedMessages.suspendedTenantAdministratorsCannotSign) : intl.formatMessage(sharedMessages.restoresTheTenantAdministratorS)} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeLifecycle}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" disabled={busy || !lifecyclePassword} onClick={() => void submitLifecycle()}>{busy ? intl.formatMessage(sharedMessages.saving) : lifecycle?.operation === 'suspend' ? intl.formatMessage(sharedMessages.suspendCustomer) : intl.formatMessage(sharedMessages.resumeCustomer)}</Button></>}>{actionError ? <Callout tone="alert" role="alert">{actionError}</Callout> : null}<Field label={intl.formatMessage(sharedMessages.yourCurrentPassword)}><PasswordInput value={lifecyclePassword} autoComplete="current-password" onChange={(e) => setLifecyclePassword(e.target.value)} /></Field></Modal>
    <Modal open={terminating !== null} role="alertdialog" onClose={closeTermination} title={intl.formatMessage({ id: "customers.management.terminateName", defaultMessage: "Terminate {name}?", description: "DESTRUCTIVE: Confirms or labels a customer or group lifecycle action." }, { name: terminating?.name ?? '' })} description={intl.formatMessage(sharedMessages.thisPermanentlyRemovesTheTenant)} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={closeTermination}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" variant="danger-primary" disabled={busy || !terminationPassword} onClick={() => void submitTermination()}>{busy ? intl.formatMessage(sharedMessages.terminating) : intl.formatMessage(sharedMessages.terminateCustomer)}</Button></>}>{actionError ? <Callout tone="alert" role="alert">{actionError}</Callout> : null}<Field label={intl.formatMessage(sharedMessages.yourCurrentPassword)} help={intl.formatMessage(sharedMessages.requiredToConfirmThisIrreversible)}><PasswordInput value={terminationPassword} autoComplete="current-password" onChange={(e) => setTerminationPassword(e.target.value)} /></Field></Modal>
    <Modal open={planCustomer !== null} onClose={() => !busy && setPlanCustomer(null)} title={intl.formatMessage({ id: "customers.management.planLimitsName", defaultMessage: "Plan limits: {name}" }, { name: planCustomer?.name ?? '' })} description={intl.formatMessage(sharedMessages.zeroMeansUnlimitedLimitsAre)} dismissOnBackdrop={false} footer={<><Button size="lg" disabled={busy} onClick={() => setPlanCustomer(null)}>{intl.formatMessage(sharedMessages.cancel)}</Button><Button size="lg" disabled={busy || !plan.oldPassword} onClick={() => void submitPlan()}>{busy ? intl.formatMessage(sharedMessages.saving) : intl.formatMessage(sharedMessages.saveLimits)}</Button></>}>{actionError ? <Callout tone="alert" role="alert">{actionError}</Callout> : null}<Field label={intl.formatMessage(sharedMessages.devices)}><Input type="number" min="0" value={plan.deviceLimit} onChange={(e) => setPlan({ ...plan, deviceLimit: Number(e.target.value) })} /></Field><Field label={intl.formatMessage(sharedMessages.users)}><Input type="number" min="0" value={plan.userLimit} onChange={(e) => setPlan({ ...plan, userLimit: Number(e.target.value) })} /></Field><Field label={intl.formatMessage(sharedMessages.personalApps)}><Input type="number" min="0" value={plan.applicationLimit} onChange={(e) => setPlan({ ...plan, applicationLimit: Number(e.target.value) })} /></Field><Field label={intl.formatMessage(sharedMessages.storageMib)}><Input type="number" min="0" value={plan.sizeLimit} onChange={(e) => setPlan({ ...plan, sizeLimit: Number(e.target.value) })} /></Field><Field label={intl.formatMessage(sharedMessages.yourCurrentPassword)}><PasswordInput value={plan.oldPassword} autoComplete="current-password" onChange={(e) => setPlan({ ...plan, oldPassword: e.target.value })} /></Field></Modal>
  </>;
}

function CustomerCard({ customer, onPlan, onLifecycle, onExport, onTerminate }: { customer: ServiceCustomer; onPlan: () => void; onLifecycle: () => void; onExport: () => void; onTerminate: () => void }) {
  const intl = useIntl();
  const suspended = customer.serviceStatus === 'suspended';
  const unlimited = intl.formatMessage(sharedMessages.unlimited);
  const limit = (value: number) => value > 0 ? value : unlimited;
  return <Card as="article" aria-label={customer.name} className="v2-service-customer-card"><div className="v2-service-customer-card__top"><div><div className="v2-service-customer-card__line"><strong>{customer.name}</strong><Badge tone={suspended ? 'warn' : 'ok'}>{suspended ? intl.formatMessage(sharedMessages.suspended) : intl.formatMessage(sharedMessages.active)}</Badge></div>{customer.description ? <span className="v2-service-customer-card__desc">{customer.description}</span> : null}</div></div><MetaGrid boxed columns="repeat(2, minmax(0, 1fr))" cells={[{ key: 'users', label: intl.formatMessage(sharedMessages.users), value: `${customer.userCount} / ${limit(customer.userLimit)}` }, { key: 'devices', label: intl.formatMessage(sharedMessages.devices), value: `${customer.deviceCount} / ${limit(customer.deviceLimit)}` }, { key: 'apps', label: intl.formatMessage(sharedMessages.personalApps), value: limit(customer.applicationLimit) }, { key: 'storage', label: intl.formatMessage(sharedMessages.storage), value: customer.sizeLimit > 0 ? `${customer.sizeLimit} MiB` : unlimited }]} /><div className="v2-service-customer-card__admin"><span>{intl.formatMessage(sharedMessages.administrator)}</span><strong>{customer.email || '—'}</strong></div><div className="v2-service-customer-card__foot"><Button size="sm" onClick={onPlan}>{intl.formatMessage(sharedMessages.plan)}</Button><Button size="sm" onClick={onLifecycle}>{suspended ? intl.formatMessage(sharedMessages.resume) : intl.formatMessage(sharedMessages.suspend)}</Button><Button size="sm" variant="ghost" onClick={onExport}>{intl.formatMessage(sharedMessages.export)}</Button><Button size="sm" variant="danger" onClick={onTerminate}>{intl.formatMessage(sharedMessages.terminate)}</Button></div></Card>;
}
