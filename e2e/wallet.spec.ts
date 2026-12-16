// nexxo-fp: 29f6320c
import { expect, test, type Browser, type Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'

// Uses only the UI names in docs/2026-12-16-wallet-plan.md, "UI names".

/** A separate browser with its own cookies and its own passkey authenticator. */
async function newPerson(browser: Browser, prefix: string) {
  const context = await browser.newContext()
  const page = await context.newPage()
  const cdp = await context.newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: {
      protocol: 'ctap2',
      transport: 'internal',
      hasResidentKey: true,
      hasUserVerification: true,
      isUserVerified: true,
      automaticPresenceSimulation: true,
    },
  })
  // The database outlives the run, so handles must be new each time.
  return { context, page, handle: `${prefix}_${randomBytes(4).toString('hex')}` }
}

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const field = (page: Page, name: string) => page.getByLabel(name, { exact: true })
const balance = (page: Page) => page.getByTestId('balance')

async function signUp(page: Page, handle: string) {
  await page.goto('/')
  await field(page, 'Handle').fill(handle)
  await button(page, 'Create account').click()
  await button(page, 'I saved my codes').click()
  await expect(balance(page)).toHaveText('$100.00')
}

test('two people sign up, one sends money, both see it', async ({ browser }) => {
  const alice = await newPerson(browser, 'alice')
  const bob = await newPerson(browser, 'bob')
  await signUp(alice.page, alice.handle)
  await signUp(bob.page, bob.handle)
  const note = `lunch ${alice.handle}`

  await button(alice.page, 'Send').click()
  await field(alice.page, 'To').fill(bob.handle)
  await field(alice.page, 'Amount').fill('12.50')
  await field(alice.page, 'Note').fill(note)
  await button(alice.page, 'Review').click()
  const sent = alice.page.waitForResponse(
    (r) => r.url().endsWith('/api/transfers') && r.request().method() === 'POST',
  )
  await button(alice.page, 'Confirm').click()
  expect((await sent).status()).toBe(200)

  // Reload, so what is checked comes from the server.
  for (const [person, other, total] of [
    [alice, bob, '$87.50'],
    [bob, alice, '$112.50'],
  ] as const) {
    await person.page.goto('/')
    await expect(balance(person.page)).toHaveText(total)
    await expect(person.page.getByText(note)).toBeVisible()
    await expect(person.page.getByText(other.handle).first()).toBeVisible()
    await expect(person.page.getByText('12.50').first()).toBeVisible()
  }

  await button(alice.page, 'Sign out').click()
  await expect(balance(alice.page)).toBeHidden()
  await alice.page.reload()
  await field(alice.page, 'Handle').fill(alice.handle)
  await button(alice.page, 'Sign in').click()
  await expect(balance(alice.page)).toHaveText('$87.50')

  await alice.context.close()
  await bob.context.close()
})
