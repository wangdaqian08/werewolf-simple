import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { gameService } from '@/services/gameService'
import { useGameStore } from '@/stores/gameStore'
import { useUserStore } from '@/stores/userStore'
import type { VoteInsight } from '@/types'

/**
 * Buying 本局VIP (perk VOTE_INSIGHT) for this game, from the notes sheet or the speech card.
 * First tap asks, second tap pays; the backend decides. After a purchase the coin balance and
 * the speech lengths are read again, so the speech card offers the VIP length without a reload.
 */
export function useVipUnlock(gameId: () => number) {
  const { t } = useI18n()
  const userStore = useUserStore()
  const gameStore = useGameStore()
  const confirming = ref(false)
  const buying = ref(false)
  const error = ref('')
  // Set after a too-few-coins refusal: the price 去充值 buys for.
  const topUpPrice = ref<number | null>(null)

  function reset() {
    confirming.value = false
    error.value = ''
    topUpPrice.value = null
  }

  /** First tap asks, the second pays. Resolves to the unlocked view, or null when nothing was bought. */
  async function tap(price: number | null): Promise<VoteInsight | null> {
    if (buying.value) return null
    if (!confirming.value) {
      confirming.value = true
      return null
    }
    buying.value = true
    error.value = ''
    topUpPrice.value = null
    try {
      const unlocked = await gameService.unlockVoteInsight(gameId())
      userStore.refreshWallet()
      void refreshGameState()
      return unlocked
    } catch (err: unknown) {
      const code = (err as { response?: { data?: { code?: string } } }).response?.data?.code
      error.value =
        (code === 'INSUFFICIENT_CREDITS' && (await shortfall(price))) || t('notes.unlockFailed')
      return null
    } finally {
      buying.value = false
      confirming.value = false
    }
  }

  // A too-few-coins refusal: how many are missing, from the balance the server has now.
  async function shortfall(price: number | null): Promise<string | null> {
    if (!(await userStore.refreshWallet())) return t('buy.shortUnknown')
    if (price == null || userStore.credits === null || price <= userStore.credits) return null
    topUpPrice.value = price
    return t('buy.short', { n: price - userStore.credits })
  }

  // Only the lengths and the lock are taken from this read, for the same turn only: an answer
  // that lands after the turn passed, or after a newer state, cannot put an older one back.
  async function refreshGameState() {
    try {
      gameStore.setStartLengths(await gameService.getState(String(gameId())))
    } catch {
      // the next game event reads the state again
    }
  }

  return { confirming, buying, error, topUpPrice, tap, reset }
}
