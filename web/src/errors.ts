// nexxo-fp: 6a26010b
import { ApiError } from './api/client'
import { go } from './route'

/** The message to show, or null after sending an expired session back to sign in. */
export function describeError(error: unknown, fallback: string): string | null {
  if (error instanceof ApiError) {
    if (error.code !== 'unauthenticated') return error.message
    go('signin')
    return null
  }
  if (error instanceof DOMException) {
    if (error.name === 'NotAllowedError' || error.name === 'AbortError') {
      return 'The passkey prompt was cancelled or timed out. Try again.'
    }
    return 'The passkey step failed. Try again.'
  }
  return fallback
}
