// nexxo-fp: cdf035ed
import { useState } from 'react'
import { usePendingSend } from './pending'
import { go, useRoute } from './route'
import Home from './screens/Home'
import RecoveryCodes from './screens/RecoveryCodes'
import Send from './screens/Send'
import SignIn from './screens/SignIn'

export default function App() {
  const route = useRoute()
  const [codes, setCodes] = useState<string[] | null>(null)
  // Held here so that leaving the send screen does not lose the idempotency key of an unconfirmed send.
  const [pending, setPending] = usePendingSend()

  if (codes) {
    return (
      <RecoveryCodes
        codes={codes}
        onSaved={() => {
          setCodes(null)
          go('home')
        }}
      />
    )
  }
  if (route === 'signin') return <SignIn onRegistered={setCodes} />
  if (route === 'send') return <Send pending={pending} onPending={setPending} />
  return <Home onSignedOut={() => setPending(null)} />
}
