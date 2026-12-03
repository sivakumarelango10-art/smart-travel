import { apiClient } from './api';
import { ApiResponse, HealthData } from '../types/api';
import { DatabaseHealthDetails } from '../types/admin';

/**
 * Health Check API Client
 */
export const healthService = {
  getHealth: async (): Promise<ApiResponse<HealthData>> => {
    const response = await apiClient.get<ApiResponse<HealthData>>('/health');
    return response.data;
  },
  getDatabaseHealth: async (): Promise<ApiResponse<DatabaseHealthDetails>> => {
    const response = await apiClient.get<ApiResponse<DatabaseHealthDetails>>('/health/db');
    return response.data;
  },
};
