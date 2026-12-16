// nexxo-fp: 100bef2c
import { useSyncExternalStore } from 'react'

export type Route = 'signin' | 'home' | 'send'

export function go(route: Route) {
  window.location.hash = `#/${route}`
}

function subscribe(onChange: () => void) {
  window.addEventListener('hashchange', onChange)
  return () => window.removeEventListener('hashchange', onChange)
}

export function useRoute(): Route {
  const hash = useSyncExternalStore(subscribe, () => window.location.hash)
  if (hash === '#/signin') return 'signin'
  return hash === '#/send' ? 'send' : 'home'
}
