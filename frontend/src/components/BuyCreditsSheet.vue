<template>
  <Teleport to="body">
    <div class="buy-backdrop" data-testid="buy-backdrop" @click="emit('close')" />
    <div class="buy-sheet" data-testid="buy-sheet" role="dialog" :aria-label="$t('buy.title')">
      <h2 class="buy-title serif">
        <span data-testid="buy-sheet-title">{{ $t('buy.title') }}</span>
        <button
          class="buy-close"
          data-testid="buy-close"
          :aria-label="$t('buy.close')"
          @click="emit('close')"
        >
          ✕
        </button>
      </h2>
      <p v-if="userStore.credits !== null" class="buy-balance" data-testid="buy-balance">
        {{ $t('buy.balance', { n: userStore.credits })
        }}<b v-if="missing > 0">{{ $t('buy.missing', { n: missing }) }}</b>
      </p>

      <!-- Guests can't buy (their identity is forgeable); the backend refuses them too. -->
      <p v-if="userStore.isGuest" class="buy-guest-note" data-testid="buy-guest-note">
        {{ $t('lobby.guestBuy') }}
      </p>
      <template v-else>
        <p v-if="inGame" class="buy-game-note" data-testid="buy-game-note">
          {{ $t('buy.gameNote') }}
        </p>
        <button
          v-for="p in products"
          :key="p.productKey"
          class="buy-row"
          :data-testid="`buy-${p.productKey}`"
          :disabled="buying"
          @click="handleBuy(p.productKey)"
        >
          <span class="buy-name">{{ productName(p.productKey, p.name) }}</span>
          <span class="buy-credits"
            >◈ {{ p.credits
            }}<template v-if="p.bonusCredits"> +{{ p.bonusCredits }}</template></span
          >
          <span class="buy-price">{{ formatMoney(p.priceCents, p.currency) }}</span>
        </button>
        <i18n-t
          keypath="lobby.purchaseTerms"
          tag="p"
          class="buy-terms"
          data-testid="buy-terms-line"
        >
          <template #terms>
            <a href="/terms.html" target="_blank" rel="noopener" data-testid="buy-terms-link">{{
              $t('lobby.termsLink')
            }}</a>
          </template>
          <template #refunds>
            <a href="/refunds.html" target="_blank" rel="noopener" data-testid="buy-refunds-link">{{
              $t('lobby.refundsLink')
            }}</a>
          </template>
        </i18n-t>
        <p v-if="buyError" class="buy-error" data-testid="buy-error">{{ buyError }}</p>
        <button v-if="loadFailed" class="buy-retry" data-testid="buy-retry" @click="loadProducts">
          {{ $t('buy.retry') }}
        </button>
      </template>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import axios from 'axios'
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { t } from '@/i18n'
import { leaveForPayment } from '@/composables/useNavigationGuard'
import { paymentService, type CreditProduct } from '@/services/paymentService'
import { useUserStore } from '@/stores/userStore'
import { formatMoney } from '@/utils/money'
import { productName } from '@/utils/productName'

const props = defineProps<{
  /** The price the player could not pay; shows how much is missing. */
  need?: number | null
  /** Opened inside a game: says the seat is kept while paying. */
  inGame?: boolean
}>()
const emit = defineEmits<{ close: [] }>()

const userStore = useUserStore()
const products = ref<CreditProduct[]>([])
const buying = ref(false)
const buyError = ref('')
const loadFailed = ref(false)
let open = true

const missing = computed(() =>
  props.need != null && userStore.credits !== null ? props.need - userStore.credits : 0,
)

async function loadProducts() {
  buyError.value = ''
  loadFailed.value = false
  try {
    products.value = await paymentService.getProducts()
  } catch {
    loadFailed.value = true
    buyError.value = t('lobby.loadProductsFail')
  }
}

async function handleBuy(productKey: string) {
  if (buying.value) return
  buyError.value = ''
  buying.value = true
  try {
    const url = await paymentService.createCheckout(productKey)
    // Closed while waiting: the player changed their mind, so stay.
    if (open) leaveForPayment(url)
  } catch (e: unknown) {
    buyError.value =
      (axios.isAxiosError(e) && (e.response?.data as { error?: string } | undefined)?.error) ||
      t('lobby.payUnavailable')
    buying.value = false
  }
}

onMounted(() => {
  // The balance always comes from the server, never from an earlier screen.
  void userStore.refreshWallet()
  if (!userStore.isGuest) void loadProducts()
})
onUnmounted(() => {
  open = false
})
</script>

<style scoped>
.buy-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(26, 20, 12, 0.4);
  z-index: 300;
}
.buy-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  max-width: 480px;
  margin: 0 auto;
  background: var(--paper);
  border-radius: 18px 18px 0 0;
  padding: 16px 16px calc(22px + env(safe-area-inset-bottom));
  display: flex;
  flex-direction: column;
  gap: 10px;
  z-index: 301;
}
.buy-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 20px;
  margin: 0;
  display: flex;
  justify-content: space-between;
  align-items: center;
  color: var(--text);
}
.buy-close {
  border: 0;
  background: none;
  font-size: 22px;
  color: var(--muted);
  width: 44px;
  height: 44px;
  margin: -10px -10px -10px 0;
  cursor: pointer;
}
.buy-balance {
  margin: 0;
  font-size: 14px;
  color: var(--muted);
}
.buy-balance b {
  color: var(--red);
}
.buy-game-note {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  background: #fff6e0;
  border: 1px solid #ecd9a6;
  border-radius: 10px;
  padding: 8px 10px;
  color: var(--text);
}
.buy-guest-note {
  margin: 0;
  font-size: 14px;
  line-height: 1.5;
  color: var(--muted);
  background: var(--card);
  border-radius: 10px;
  padding: 10px 12px;
}
.buy-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 14px;
  font-family: inherit;
  font-size: 16px;
  color: var(--text);
  cursor: pointer;
  min-height: 52px;
}
.buy-row:last-of-type {
  border-color: var(--gold);
  background: #fbf5e6;
}
.buy-row:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
.buy-name {
  flex: 1;
  text-align: left;
}
.buy-credits {
  color: var(--gold);
  font-weight: 700;
}
.buy-price {
  min-width: 76px;
  text-align: right;
  color: var(--muted);
}
.buy-terms {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
  text-align: center;
}
.buy-terms a {
  color: var(--muted);
  text-decoration: underline;
}
.buy-error {
  margin: 0;
  font-size: 14px;
  color: var(--red);
  text-align: center;
}
.buy-retry {
  align-self: center;
  border: 1px solid var(--border);
  background: var(--card);
  border-radius: 999px;
  padding: 4px 12px;
  font: inherit;
  color: var(--text);
  cursor: pointer;
}
</style>
