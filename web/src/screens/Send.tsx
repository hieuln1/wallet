// nexxo-fp: 3553e872
import { useEffect, useState, type FormEvent } from 'react'
import { api, type Schemas } from '../api/client'
import { describeError } from '../errors'
import { HANDLE_HELP, normaliseHandle } from '../handle'
import { formatCents, parseAmountToCents } from '../money'
import { go } from '../route'

/** A submitted send that the server has not yet confirmed. */
export type Pending = {
  from: string
  to: string
  typedAmount: string
  amount: string
  note: string
  key: string
}

type Props = { pending: Pending | null; onPending: (pending: Pending | null) => void }

export default function Send({ pending, onPending }: Props) {
  const [me, setMe] = useState<Schemas['Me'] | null>(null)
  const [to, setTo] = useState('')
  const [amount, setAmount] = useState('')
  const [note, setNote] = useState('')
  const [confirming, setConfirming] = useState<Pending | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)

  // The unconfirmed send as it was when the screen opened: it fills the form once.
  const [opened] = useState(pending)

  useEffect(() => {
    let current = true
    api.me().then(
      (next) => {
        if (!current) return
        if (opened?.from === next.handle) {
          setTo(opened.to)
          setAmount(opened.typedAmount)
          setNote(opened.note)
        }
        setMe(next)
      },
      (error) => {
        if (current) setMessage(describeError(error, 'Could not load. Check your connection and reload.'))
      },
    )
    return () => {
      current = false
    }
  }, [opened])

  async function review(event: FormEvent, from: string) {
    event.preventDefault()
    const handle = normaliseHandle(to)
    const cents = parseAmountToCents(amount)
    if (!handle) return setMessage(HANDLE_HELP)
    if (handle === from) return setMessage('You cannot send money to yourself.')
    if (!cents) return setMessage('Enter an amount from 0.01 to 10000, like 12.50, without commas.')
    setBusy(true)
    setMessage(null)
    try {
      await api.recipient(handle)
      const unchanged =
        pending?.from === from && pending.to === handle && pending.amount === cents && pending.note === note
      const next = {
        from,
        to: handle,
        typedAmount: amount,
        amount: cents,
        note,
        // Same transfer, same key: the server then pays it at most once.
        key: unchanged ? pending.key : crypto.randomUUID(),
      }
      setConfirming(next)
    } catch (error) {
      setMessage(describeError(error, 'Could not check the recipient. Try again.'))
    } finally {
      setBusy(false)
    }
  }

  async function confirm(transfer: Pending) {
    setBusy(true)
    setMessage(null)
    // Saved before the request leaves: the answer may never arrive.
    onPending(transfer)
    try {
      await api.send(
        { to: transfer.to, amount: transfer.amount, ...(transfer.note && { note: transfer.note }) },
        transfer.key,
      )
      onPending(null)
      go('home')
    } catch (error) {
      setMessage(
        describeError(error, 'No answer from the server. Press Confirm to try again; you will not be charged twice.'),
      )
      setBusy(false)
    }
  }

  return (
    <main>
      <h1>Send money</h1>
      {message && <p role="alert">{message}</p>}
      {!confirming && me && pending?.from === me.handle && (
        <p role="status">
          Your last send of {formatCents(pending.amount)} to {pending.to} may not have gone through. Review and Confirm
          it unchanged to finish it; it will not be paid twice.
        </p>
      )}
      {!me ? (
        !message && <p>Loading…</p>
      ) : confirming ? (
        <>
          <p>
            Send <strong>{formatCents(confirming.amount)}</strong> to <strong>{confirming.to}</strong>?
          </p>
          {confirming.note && <p>{confirming.note}</p>}
          <button type="button" disabled={busy} onClick={() => void confirm(confirming)}>
            Confirm
          </button>
          <button
            type="button"
            className="secondary"
            disabled={busy}
            onClick={() => {
              setConfirming(null)
              setMessage(null)
            }}
          >
            Back
          </button>
        </>
      ) : (
        <>
          <p>Balance {formatCents(me.balance)}</p>
          <form onSubmit={(event) => void review(event, me.handle)}>
            <label>
              To
              <input
                value={to}
                onChange={(event) => setTo(event.target.value)}
                autoCapitalize="none"
                autoComplete="off"
                spellCheck={false}
              />
            </label>
            <label>
              Amount
              <input value={amount} onChange={(event) => setAmount(event.target.value)} inputMode="decimal" />
            </label>
            <label>
              Note
              <input value={note} onChange={(event) => setNote(event.target.value)} maxLength={140} />
            </label>
            <button type="submit" disabled={busy}>
              Review
            </button>
            <button type="button" className="secondary" onClick={() => go('home')}>
              Cancel
            </button>
          </form>
        </>
      )}
    </main>
  )
}
