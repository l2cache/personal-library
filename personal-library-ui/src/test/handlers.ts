import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

export type SystemInfo = components['schemas']['SystemInfo']

export const sampleSystemInfo: SystemInfo = {
  applicationName: 'personal-library-service',
  applicationVersion: '0.1.0',
  databaseVersion: '18.1',
  pgvectorVersion: '0.8.7',
  modelProfile: 'stub',
  activeProfiles: ['stub'],
}

export function systemInfoHandler(info: SystemInfo = sampleSystemInfo) {
  return http.get('/api/system/info', () => HttpResponse.json(info))
}