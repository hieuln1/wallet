// nexxo-fp: 83069b32
// Money stays a string of integer cents. BigInt is used for the range check; no floating point.
const MAX_CENTS = 1_000_000n

export function parseAmountToCents(input: string): string | null {
  const match = /^(\d{1,5})(?:\.(\d{1,2}))?$/.exec(input.trim())
  if (!match) return null
  const cents = BigInt(match[1] + (match[2] ?? '').padEnd(2, '0'))
  return cents >= 1n && cents <= MAX_CENTS ? cents.toString() : null
}

export function formatCents(cents: string): string {
  const digits = cents.padStart(3, '0')
  const dollars = digits.slice(0, -2).replace(/\B(?=(\d{3})+$)/g, ',')
  return `$${dollars}.${digits.slice(-2)}`
}
