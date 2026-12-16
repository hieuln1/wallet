// nexxo-fp: 738d44a9
import { describe, expect, it } from 'vitest'
import { formatCents, parseAmountToCents } from './money'

describe('parseAmountToCents', () => {
  it.each([
    ['12.5', '1250'],
    [' 5 ', '500'],
    ['0.01', '1'],
    ['10000', '1000000'],
    ['007.05', '705'],
  ])('reads %j exactly as %s cents', (input, cents) => {
    expect(parseAmountToCents(input)).toBe(cents)
  })

  it.each(['1,000', '12.505', '1e3', '-5', '0', '0.00', '10000.01', '', '.5', '5.', '$5', '100000'])(
    'rejects %j',
    (input) => {
      expect(parseAmountToCents(input)).toBeNull()
    },
  )
})

describe('formatCents', () => {
  it.each([
    ['123456', '$1,234.56'],
    ['10000', '$100.00'],
    ['1', '$0.01'],
    ['0', '$0.00'],
    ['900719925474099312', '$9,007,199,254,740,993.12'],
  ])('formats %s as %s', (cents, text) => {
    expect(formatCents(cents)).toBe(text)
  })
})
