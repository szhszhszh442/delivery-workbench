interface CsrfToken {
  token: string
  headerName: string
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string, readonly code?: string,
    readonly details?: Record<string, unknown>, readonly requestId?: string) {
    super(message)
  }
}

export function describeApiError(failure: unknown, fallback = '暂时无法完成请求，可以重试') {
  if (!(failure instanceof ApiError)) return fallback
  const message = failure.status === 404 ? '无法访问此内容' : failure.message
  return failure.requestId ? `${message}（请求编号 ${failure.requestId}）` : message
}

export async function request<T>(path: string, options?: RequestInit): Promise<T> {
  const timeout = AbortSignal.timeout(8000)
  const response = await fetch(`/api/v1${path}`, {
    ...options,
    credentials: 'same-origin',
    signal: options?.signal ? AbortSignal.any([options.signal, timeout]) : timeout,
  })
  const payload = await response.json().catch(() => null)
  if (!response.ok || payload?.data === undefined) {
    throw new ApiError(response.status, payload?.error?.message ?? '暂时无法完成请求',
      payload?.error?.code, payload?.error?.details, payload?.requestId)
  }
  return payload.data as T
}

export type WriteMethod = 'POST' | 'PATCH' | 'PUT' | 'DELETE'

export async function writeJson<T>(path: string, body: object, key?: string, method: WriteMethod = 'POST'): Promise<T> {
  const csrf = await request<CsrfToken>('/auth/csrf')
  return request<T>(path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      [csrf.headerName]: csrf.token,
      ...(key === undefined ? {} : { 'Idempotency-Key': key }),
    },
    body: JSON.stringify(body),
  })
}
