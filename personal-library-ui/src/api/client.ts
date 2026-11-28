import type { components } from './schema'

export type SystemInfo = components['schemas']['SystemInfo']

async function getJson<T>(path: string): Promise<T> {
  const response = await fetch(path, { headers: { Accept: 'application/json' } })
  if (!response.ok) {
    throw new Error(`GET ${path} failed with status ${response.status}`)
  }
  return (await response.json()) as T
}

export const api = {
  systemInfo: () => getJson<SystemInfo>('/api/system/info'),
}