import { request, writeJson } from '@/shared/api/http'

export interface CurrentUser {
  id: string
  loginName: string
  displayName: string
}

export function getCurrentUser(signal?: AbortSignal): Promise<CurrentUser> {
  return request('/me', { signal })
}

export function login(loginName: string, password: string): Promise<CurrentUser> {
  return writeJson('/auth/login', { loginName, password })
}

export function logout(): Promise<{ loggedOut: boolean }> {
  return writeJson('/auth/logout', {})
}
