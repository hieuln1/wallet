// nexxo-fp: afaee292
import { useState } from 'react'
import type { Pending } from './screens/Send'

const STORAGE_KEY = 'wallet.pendingSend'

function load(): Pending | null {
  try {
    return JSON.parse(window.localStorage.getItem(STORAGE_KEY) ?? 'null') as Pending | null
  } catch {
    return null
  }
}

/**
 * The send that was submitted but not yet confirmed, with its idempotency key. It is stored in the
 * browser so that a reload or a closed tab cannot turn a retry into a second payment.
 */
export function usePendingSend() {
  const [pending, setState] = useState(load)

  function setPending(next: Pending | null) {
    setState(next)
    try {
      if (next) window.localStorage.setItem(STORAGE_KEY, JSON.stringify(next))
      else window.localStorage.removeItem(STORAGE_KEY)
    } catch {
      // Storage can be blocked; the key then lasts only until the page reloads.
    }
  }

  return [pending, setPending] as const
}
