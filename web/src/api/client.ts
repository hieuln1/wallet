// nexxo-fp: 57676f45
import type { components } from './schema'

export type Schemas = components['schemas']
type ErrorCode = Schemas['Error']['error']['code']

/** An error the server described. Anything else thrown here means the outcome is unknown. */
export class ApiError extends Error {
  readonly code: ErrorCode
  constructor(code: ErrorCode, message: string) {
    super(message)
    this.code = code
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, init)
  if (response.status === 204) return undefined as T
  const body = await response.json()
  if (response.ok) return body as T
  const { code, message } = (body as Schemas['Error']).error
  throw new ApiError(code, message)
}

function post<T>(path: string, body?: unknown, headers?: Record<string, string>) {
  return request<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export const api = {
  registerOptions: (handle: string) => post<Schemas['Ceremony']>('/api/auth/register/options', { handle }),
  registerVerify: (result: Schemas['CeremonyResult']) => post<Schemas['Registered']>('/api/auth/register/verify', result),
  loginOptions: (handle: string) => post<Schemas['Ceremony']>('/api/auth/login/options', { handle }),
  loginVerify: (result: Schemas['CeremonyResult']) => post<Schemas['Handle']>('/api/auth/login/verify', result),
  recoverOptions: (handle: string, code: string) =>
    post<Schemas['Ceremony']>('/api/auth/recover/options', { handle, code }),
  recoverVerify: (result: Schemas['CeremonyResult']) => post<Schemas['Handle']>('/api/auth/recover/verify', result),
  logout: () => post<void>('/api/auth/logout'),
  me: () => request<Schemas['Me']>('/api/me'),
  recipient: (handle: string) => request<Schemas['Handle']>(`/api/recipients/${encodeURIComponent(handle)}`),
  transfers: (cursor?: string) =>
    request<Schemas['TransferPage']>(
      cursor ? `/api/transfers?cursor=${encodeURIComponent(cursor)}` : '/api/transfers',
    ),
  send: (transfer: Schemas['TransferRequest'], idempotencyKey: string) =>
    post<Schemas['TransferResult']>('/api/transfers', transfer, { 'Idempotency-Key': idempotencyKey }),
}
