import { hashPassword } from './auth';
import { apiClient } from './client';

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
}

export interface CreateServiceCustomer {
  name: string;
  description?: string;
  email: string;
  administratorName: string;
  oldPassword: string;
}

export const listServiceCustomers = () => apiClient.get<ServiceCustomer[]>('/private/service/customers');
export const createServiceCustomer = (body: CreateServiceCustomer) =>
  apiClient.post<string>('/private/service/customers', { ...body, oldPassword: hashPassword(body.oldPassword) });
export const suspendServiceCustomer = (id: number, oldPassword: string) =>
  apiClient.post<void>(`/private/service/customers/${id}/suspend`, { oldPassword: hashPassword(oldPassword) });
export const resumeServiceCustomer = (id: number, oldPassword: string) =>
  apiClient.post<void>(`/private/service/customers/${id}/resume`, { oldPassword: hashPassword(oldPassword) });
export const exportServiceCustomer = (id: number) => apiClient.get<Record<string, unknown>>(`/private/service/customers/${id}/export`);
export const deleteServiceCustomer = (id: number, oldPassword: string, terminateDevices = false) =>
  apiClient.del<void>(`/private/service/customers/${id}`, { oldPassword: hashPassword(oldPassword), terminateDevices });
