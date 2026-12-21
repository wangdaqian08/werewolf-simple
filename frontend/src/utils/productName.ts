import { i18n } from '@/i18n'

// The server sends the database pack name (Simplified Chinese); the locale files win for a key they know.
export function productName(productKey: string, serverName: string): string {
  const key = `productName.${productKey}`
  return i18n.global.te(key) ? i18n.global.t(key) : serverName
}
