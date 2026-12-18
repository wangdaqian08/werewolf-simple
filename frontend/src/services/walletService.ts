import http from './http'
import type { MyPerkActivation, RewardRule, Wallet } from '@/types'

export const walletService = {
  async getWallet(): Promise<Wallet> {
    const { data } = await http.get<Wallet>('/wallet')
    return data
  },

  /** The caller's own perk activation history (most recent first). */
  async getMyPerks(): Promise<MyPerkActivation[]> {
    const { data } = await http.get<MyPerkActivation[]>('/perks/my')
    return data
  },

  /** The caller's own perk rows of one game (the result page's 本局道具). */
  async getGamePerks(gameId: number): Promise<MyPerkActivation[]> {
    const { data } = await http.get<MyPerkActivation[]>('/perks/my', { params: { gameId } })
    return data
  },

  /** The scoring table, straight from the rules settlement runs on. */
  async getRewardRules(): Promise<RewardRule[]> {
    const { data } = await http.get<RewardRule[]>('/rewards/rules')
    return data
  },
}
