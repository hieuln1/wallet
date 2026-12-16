// nexxo-fp: e43a117e
import { useEffect, useState } from 'react'
import { api, type Schemas } from '../api/client'
import { describeError } from '../errors'
import { formatCents } from '../money'
import { go } from '../route'

const LOAD_FAILED = 'Could not load. Check your connection and reload.'

export default function Home({ onSignedOut }: { onSignedOut: () => void }) {
  const [me, setMe] = useState<Schemas['Me'] | null>(null)
  const [items, setItems] = useState<Schemas['Transfer'][]>([])
  const [cursor, setCursor] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)

  useEffect(() => {
    let current = true
    Promise.all([api.me(), api.transfers()]).then(
      ([nextMe, page]) => {
        if (!current) return
        setMe(nextMe)
        setItems(page.items)
        setCursor(page.nextCursor ?? null)
      },
      (error) => {
        if (current) setMessage(describeError(error, LOAD_FAILED))
      },
    )
    return () => {
      current = false
    }
  }, [])

  async function loadMore(from: string) {
    setBusy(true)
    setMessage(null)
    try {
      const page = await api.transfers(from)
      setItems((shown) => [...shown, ...page.items])
      setCursor(page.nextCursor ?? null)
    } catch (error) {
      setMessage(describeError(error, LOAD_FAILED))
    } finally {
      setBusy(false)
    }
  }

  async function signOut() {
    setMessage(null)
    try {
      await api.logout()
    } catch (error) {
      const text = describeError(error, 'Could not sign out. Try again.')
      if (text) return setMessage(text)
    }
    onSignedOut()
    go('signin')
  }

  return (
    <main>
      <h1>Wallet</h1>
      {message && <p role="alert">{message}</p>}
      {!me ? (
        !message && <p>Loading…</p>
      ) : (
        <>
          <p>Signed in as {me.handle}</p>
          <p className="balance" data-testid="balance">
            {formatCents(me.balance)}
          </p>
          <button type="button" onClick={() => go('send')}>
            Send
          </button>
          <h2>History</h2>
          {items.length === 0 && <p>No transfers yet.</p>}
          <ul className="history">
            {items.map((item) => (
              <li key={item.id}>
                <span>
                  {item.direction === 'in' ? 'From ' : 'To '}
                  <strong>{item.counterparty}</strong>
                </span>
                <span>{(item.direction === 'in' ? '+' : '−') + formatCents(item.amount)}</span>
                <small>
                  {new Date(item.createdAt).toLocaleString()} · balance {formatCents(item.balanceAfter)}
                </small>
                {item.note && <small>{item.note}</small>}
              </li>
            ))}
          </ul>
          {cursor && (
            <button type="button" className="secondary" disabled={busy} onClick={() => void loadMore(cursor)}>
              Load more
            </button>
          )}
          <button type="button" className="secondary" onClick={() => void signOut()}>
            Sign out
          </button>
        </>
      )}
    </main>
  )
}
