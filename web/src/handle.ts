// nexxo-fp: 7ee25077
export const HANDLE_HELP = 'A handle is 3 to 20 letters, digits or _.'

/** Trimmed and lowercased, or null if it cannot be a handle. */
export function normaliseHandle(input: string): string | null {
  const handle = input.trim().toLowerCase()
  return /^[a-z0-9_]{3,20}$/.test(handle) ? handle : null
}
