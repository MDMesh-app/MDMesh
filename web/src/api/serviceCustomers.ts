import { hashPassword } from './auth';
import { apiClient, deleteWithBody } from './client';

export interface ServiceCustomer {
  id: number;
  name: string;
  description?: string;
  email?: string;
  serviceStatus?: 'active' | 'suspended';
  registrationTime?: number;
  lastLoginTime?: number;
  deviceCount: number;
  userCount: number;
  deviceLimit: number;
  userLimit: number;
  applicationLimit: number;
  sizeLimit: number;
}

export interface CreateServiceCustomer {
  name: string;
  description?: string;
  email: string;
  administratorName: string;
  oldPassword: string;
}
export interface ServiceCustomerLimits {
  deviceLimit: number;
  userLimit: number;
  applicationLimit: number;
  /** MiB; zero means unlimited. */
  sizeLimit: number;
  oldPassword: string;
}
export type SharedOperatingProfile = 'trusted-family' | 'service-provider';
export interface SharedOperatingProfileView { profile: SharedOperatingProfile; platformDeviceCount?: number; }

export const listServiceCustomers = (signal?: AbortSignal) => apiClient.get<ServiceCustomer[]>('/private/service/customers', signal);
/** Read-only plan/usage view for the signed-in service customer. */
export const getServiceCustomerPlan = () => apiClient.get<ServiceCustomer>('/private/service/customers/plan');
export const getSharedOperatingProfile = () => apiClient.get<SharedOperatingProfileView>('/private/service/customers/profile');
export const updateSharedOperatingProfile = (profile: SharedOperatingProfile, oldPassword: string, confirmation: string) =>
  apiClient.post<SharedOperatingProfileView>('/private/service/customers/profile', { profile, confirmation, oldPassword: hashPassword(oldPassword) });
export const createServiceCustomer = (body: CreateServiceCustomer) =>
  apiClient.post<string>('/private/service/customers', { ...body, oldPassword: hashPassword(body.oldPassword) });
export const suspendServiceCustomer = (id: number, oldPassword: string) =>
  apiClient.post<void>(`/private/service/customers/${id}/suspend`, { oldPassword: hashPassword(oldPassword) });
export const resumeServiceCustomer = (id: number, oldPassword: string) =>
  apiClient.post<void>(`/private/service/customers/${id}/resume`, { oldPassword: hashPassword(oldPassword) });
export const updateServiceCustomerLimits = (id: number, body: ServiceCustomerLimits) =>
  apiClient.post<void>(`/private/service/customers/${id}/limits`, { ...body, oldPassword: hashPassword(body.oldPassword) });
export const exportServiceCustomer = (id: number) => apiClient.get<Record<string, unknown>>(`/private/service/customers/${id}/export`);
export const deleteServiceCustomer = (id: number, oldPassword: string, terminateDevices = false) =>
  deleteWithBody<void>(`/private/service/customers/${id}`, { oldPassword: hashPassword(oldPassword), terminateDevices });
