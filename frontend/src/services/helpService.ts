import http from './http'
import type { HelpFacts } from '@/types'

export const helpService = {
  /** Public prices, reward rules and refund limits for the 功能介紹 page. */
  async getFacts(): Promise<HelpFacts> {
    const { data } = await http.get<HelpFacts>('/help/facts')
    return data
  },
}
