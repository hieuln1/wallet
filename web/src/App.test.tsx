// nexxo-fp: cbd7f746
// @vitest-environment jsdom
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { delay, http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import App from './App'

const server = setupServer()
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }))
afterAll(() => server.close())

const create = vi.fn()
const get = vi.fn()

beforeEach(() => {
  vi.stubGlobal('PublicKeyCredential', {
    parseCreationOptionsFromJSON: (json: unknown) => json,
    parseRequestOptionsFromJSON: (json: unknown) => json,
  })
  Object.defineProperty(navigator, 'credentials', { configurable: true, value: { create, get } })
})

afterEach(() => {
  cleanup()
  server.resetHandlers()
  vi.unstubAllGlobals()
  vi.resetAllMocks()
  window.location.hash = ''
  window.localStorage.clear()
})

const passkey = { toJSON: () => ({ id: 'cred' }) }
const ceremony = { flowId: '00000000-0000-0000-0000-0000000000aa', publicKey: { challenge: 'x' } }
const codes = Array.from({ length: 10 }, (_, i) => `code-${i}`)
const error = (code: string, status: number) =>
  HttpResponse.json({ error: { code, message: `server says ${code}` } }, { status })

const sent = {
  transfer: {
    id: '00000000-0000-0000-0000-000000000009',
    direction: 'out',
    counterparty: 'bob',
    amount: '1250',
    note: '',
    balanceAfter: '8750',
    createdAt: '2026-12-16T10:00:00Z',
  },
  balance: '8750',
}

/** A signed-in alice with 100.00, and bob as a known recipient. */
function signedIn() {
  server.use(
    http.get('*/api/me', () => HttpResponse.json({ handle: 'alice', balance: '10000' })),
    http.get('*/api/transfers', () => HttpResponse.json({ items: [], nextCursor: null })),
    http.get('*/api/recipients/:handle', ({ params }) => HttpResponse.json({ handle: params.handle })),
  )
}

/** Records every POST /api/transfers and answers the n-th one with answers[n]. */
function transfers(...answers: (() => Response | Promise<Response>)[]) {
  const seen: { key: string | null; body: unknown }[] = []
  server.use(
    http.post('*/api/transfers', async ({ request }) => {
      seen.push({ key: request.headers.get('Idempotency-Key'), body: await request.json() })
      return answers[Math.min(seen.length, answers.length) - 1]()
    }),
  )
  return seen
}

async function openConfirm(amount = '12.50') {
  const user = userEvent.setup()
  window.location.hash = '#/send'
  render(<App />)
  await user.type(await screen.findByLabelText('To'), ' Bob ')
  await user.type(screen.getByLabelText('Amount'), amount)
  await user.click(screen.getByRole('button', { name: 'Review' }))
  await screen.findByRole('button', { name: 'Confirm' })
  return user
}

const confirm = () => screen.getByRole('button', { name: 'Confirm' }) as HTMLButtonElement

describe('sending', () => {
  it('retryReusesIdempotencyKey', async () => {
    signedIn()
    const seen = transfers(
      () => HttpResponse.error(),
      () => HttpResponse.json(sent),
    )
    const user = await openConfirm()

    await user.click(confirm())
    await screen.findByRole('alert')
    await user.click(confirm())

    await waitFor(() => expect(window.location.hash).toBe('#/home'))
    expect(seen).toHaveLength(2)
    expect(seen[0].key).toMatch(/^[0-9a-f-]{36}$/)
    expect(seen[1].key).toBe(seen[0].key)
    expect(seen[1].body).toEqual({ to: 'bob', amount: '1250' })
  })

  it('keeps the key when the user goes back without editing', async () => {
    signedIn()
    const seen = transfers(
      () => HttpResponse.error(),
      () => HttpResponse.json(sent),
    )
    const user = await openConfirm()
    await user.click(confirm())
    await screen.findByRole('alert')

    window.location.hash = '#/home'
    await user.click(await screen.findByRole('button', { name: 'Send' }))
    await user.click(await screen.findByRole('button', { name: 'Review' }))
    await user.click(await screen.findByRole('button', { name: 'Confirm' }))

    await waitFor(() => expect(seen).toHaveLength(2))
    expect(seen[1].key).toBe(seen[0].key)
  })

  it('uses a new key once the transfer is edited', async () => {
    signedIn()
    const seen = transfers(
      () => HttpResponse.error(),
      () => HttpResponse.json(sent),
    )
    const user = await openConfirm()
    await user.click(confirm())
    await screen.findByRole('alert')

    await user.click(screen.getByRole('button', { name: 'Back' }))
    await user.clear(screen.getByLabelText('Amount'))
    await user.type(screen.getByLabelText('Amount'), '13')
    await user.click(screen.getByRole('button', { name: 'Review' }))
    await user.click(await screen.findByRole('button', { name: 'Confirm' }))

    await waitFor(() => expect(seen).toHaveLength(2))
    expect(seen[1].key).not.toBe(seen[0].key)
  })

  it('keeps the key across a page reload, so the send is not paid twice', async () => {
    signedIn()
    const seen = transfers(
      () => HttpResponse.error(),
      () => HttpResponse.json(sent),
    )
    let user = await openConfirm()
    await user.click(confirm())
    await screen.findByRole('alert')

    cleanup() // the reload: all in-memory state is gone
    user = userEvent.setup()
    render(<App />)
    expect((await screen.findByRole('status')).textContent).toMatch(/may not have gone through/i)
    await user.click(screen.getByRole('button', { name: 'Review' }))
    await user.click(await screen.findByRole('button', { name: 'Confirm' }))

    await waitFor(() => expect(seen).toHaveLength(2))
    expect(seen[1].key).toBe(seen[0].key)
    expect(seen[1].body).toEqual(seen[0].body)
    await waitFor(() => expect(window.localStorage.length).toBe(0))
  })

  it('keeps the key when the page reloads before any answer arrives', async () => {
    signedIn()
    const seen = transfers(
      async () => {
        await delay('infinite')
        return HttpResponse.json(sent)
      },
      () => HttpResponse.json(sent),
    )
    let user = await openConfirm()
    await user.click(confirm())
    await waitFor(() => expect(seen).toHaveLength(1))

    cleanup()
    user = userEvent.setup()
    render(<App />)
    await screen.findByRole('status')
    await user.click(screen.getByRole('button', { name: 'Review' }))
    await user.click(await screen.findByRole('button', { name: 'Confirm' }))

    await waitFor(() => expect(seen).toHaveLength(2))
    expect(seen[1].key).toBe(seen[0].key)
  })

  it('pays once on a double click', async () => {
    signedIn()
    const seen = transfers(async () => {
      await delay(50)
      return HttpResponse.json(sent)
    })
    const user = await openConfirm()

    await user.dblClick(confirm())

    expect(confirm().disabled).toBe(true)
    await waitFor(() => expect(window.location.hash).toBe('#/home'))
    expect(seen).toHaveLength(1)
  })

  it('does not review an amount it cannot read exactly', async () => {
    signedIn()
    const user = userEvent.setup()
    window.location.hash = '#/send'
    render(<App />)
    await user.type(await screen.findByLabelText('To'), 'bob')
    await user.type(screen.getByLabelText('Amount'), '1,000')
    await user.click(screen.getByRole('button', { name: 'Review' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/amount/i)
    expect(screen.queryByRole('button', { name: 'Confirm' })).toBeNull()
  })

  it('unauthenticatedReturnsToSignIn', async () => {
    signedIn()
    transfers(() => error('unauthenticated', 401))
    const user = await openConfirm()

    await user.click(confirm())

    expect(await screen.findByRole('button', { name: 'Sign in' })).toBeTruthy()
    expect(window.location.hash).toBe('#/signin')
  })
})

describe('signing in', () => {
  it('cancelledPasskeyShowsRetry', async () => {
    server.use(http.post('*/api/auth/login/options', () => HttpResponse.json(ceremony)))
    get.mockRejectedValue(new DOMException('no', 'NotAllowedError'))
    const user = userEvent.setup()
    window.location.hash = '#/signin'
    render(<App />)

    await user.type(screen.getByLabelText('Handle'), 'alice')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/cancelled/i)
    const button = screen.getByRole('button', { name: 'Sign in' }) as HTMLButtonElement
    expect(button.disabled).toBe(false)
    await user.click(button)
    await waitFor(() => expect(get).toHaveBeenCalledTimes(2))
  })

  it('shows the recovery codes after sign up, then home with the balance', async () => {
    signedIn()
    const bodies: unknown[] = []
    server.use(
      http.post('*/api/auth/register/options', async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json(ceremony)
      }),
      http.post('*/api/auth/register/verify', async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json({ handle: 'alice', recoveryCodes: codes })
      }),
    )
    create.mockResolvedValue(passkey)
    const user = userEvent.setup()
    window.location.hash = '#/signin'
    render(<App />)

    await user.type(screen.getByLabelText('Handle'), ' Alice ')
    await user.click(screen.getByRole('button', { name: 'Create account' }))
    expect(await screen.findByText('code-9')).toBeTruthy()
    await user.click(screen.getByRole('button', { name: 'I saved my codes' }))

    expect((await screen.findByTestId('balance')).textContent).toBe('$100.00')
    expect(bodies).toEqual([{ handle: 'alice' }, { flowId: ceremony.flowId, credential: { id: 'cred' } }])
  })

  it('recovers with a code', async () => {
    signedIn()
    const bodies: unknown[] = []
    server.use(
      http.post('*/api/auth/recover/options', async ({ request }) => {
        bodies.push(await request.json())
        return HttpResponse.json(ceremony)
      }),
      http.post('*/api/auth/recover/verify', () => HttpResponse.json({ handle: 'alice' })),
    )
    create.mockResolvedValue(passkey)
    const user = userEvent.setup()
    window.location.hash = '#/signin'
    render(<App />)

    await user.type(screen.getByLabelText('Handle'), 'alice')
    await user.click(screen.getByRole('button', { name: 'Use a recovery code' }))
    await user.type(screen.getByLabelText('Recovery code'), ' code-1 ')
    await user.click(screen.getByRole('button', { name: 'Use a recovery code' }))

    await screen.findByTestId('balance')
    expect(bodies).toEqual([{ handle: 'alice', code: 'code-1' }])
  })
})

describe('home', () => {
  it('lists history, loads more, and signs out', async () => {
    signedIn()
    server.use(
      http.get('*/api/transfers', ({ request }) =>
        new URL(request.url).searchParams.get('cursor') === '7'
          ? HttpResponse.json({ items: [{ ...sent.transfer, id: 'b', counterparty: 'carol' }], nextCursor: null })
          : HttpResponse.json({ items: [sent.transfer], nextCursor: '7' }),
      ),
      http.post('*/api/auth/logout', () => new HttpResponse(null, { status: 204 })),
    )
    const user = userEvent.setup()
    render(<App />)

    expect(await screen.findByText('bob')).toBeTruthy()
    expect(screen.getByText('−$12.50')).toBeTruthy()
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    expect(await screen.findByText('carol')).toBeTruthy()

    await user.click(screen.getByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('button', { name: 'Sign in' })).toBeTruthy()
  })
})
