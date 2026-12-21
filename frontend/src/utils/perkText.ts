import { i18n } from '@/i18n'

// The server sends the database text (Simplified Chinese); the locale files win for a code they know.
function perkText(code: string, field: 'name' | 'desc', serverText: string): string {
  const key = `perkText.${code}.${field}`
  return i18n.global.te(key) ? i18n.global.t(key) : serverText
}

export const perkName = (code: string, serverName: string) => perkText(code, 'name', serverName)
export const perkDesc = (code: string, serverDesc: string) => perkText(code, 'desc', serverDesc)
