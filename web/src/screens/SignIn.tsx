// nexxo-fp: a1dbec51
import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import { describeError } from '../errors'
import { HANDLE_HELP, normaliseHandle } from '../handle'
import { createPasskey, getPasskey } from '../passkey'
import { go } from '../route'

export default function SignIn({ onRegistered }: { onRegistered: (codes: string[]) => void }) {
  const [handle, setHandle] = useState('')
  const [code, setCode] = useState('')
  const [recovering, setRecovering] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)

  async function run(action: (name: string) => Promise<void>) {
    const name = normaliseHandle(handle)
    if (!name) return setMessage(HANDLE_HELP)
    setBusy(true)
    setMessage(null)
    try {
      await action(name)
    } catch (error) {
      setMessage(describeError(error, error instanceof Error ? error.message : 'Something went wrong. Try again.'))
    } finally {
      setBusy(false)
    }
  }

  const signUp = () =>
    run(async (name) => {
      const credential = await createPasskey(await api.registerOptions(name))
      const registered = await api.registerVerify(credential)
      onRegistered(registered.recoveryCodes)
    })

  const signIn = () =>
    run(async (name) => {
      await api.loginVerify(await getPasskey(await api.loginOptions(name)))
      go('home')
    })

  const recover = () =>
    run(async (name) => {
      if (!code.trim()) return setMessage('Enter a recovery code.')
      await api.recoverVerify(await createPasskey(await api.recoverOptions(name, code.trim())))
      go('home')
    })

  function submit(event: FormEvent) {
    event.preventDefault()
    void (recovering ? recover() : signIn())
  }

  function switchMode(next: boolean) {
    setRecovering(next)
    setMessage(null)
  }

  return (
    <main>
      <h1>Wallet</h1>
      <p>Demo money only.</p>
      <form onSubmit={submit}>
        <label>
          Handle
          <input
            value={handle}
            onChange={(event) => setHandle(event.target.value)}
            autoComplete="username"
            autoCapitalize="none"
            spellCheck={false}
          />
        </label>
        {recovering ? (
          <>
            <label>
              Recovery code
              <input
                value={code}
                onChange={(event) => setCode(event.target.value)}
                autoComplete="off"
                autoCapitalize="none"
                spellCheck={false}
              />
            </label>
            <button key="recover" type="submit" disabled={busy}>
              Use a recovery code
            </button>
            <button type="button" className="secondary" disabled={busy} onClick={() => switchMode(false)}>
              Back
            </button>
          </>
        ) : (
          <>
            <button key="signin" type="submit" disabled={busy}>
              Sign in
            </button>
            <button type="button" className="secondary" disabled={busy} onClick={() => void signUp()}>
              Create account
            </button>
            <button key="torecover" type="button" className="secondary" disabled={busy} onClick={() => switchMode(true)}>
              Use a recovery code
            </button>
          </>
        )}
      </form>
      {message && <p role="alert">{message}</p>}
    </main>
  )
}
