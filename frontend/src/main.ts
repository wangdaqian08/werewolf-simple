import { createApp } from 'vue'
import { createPinia } from 'pinia'
// Only ElMessage is used; it is imported where needed, so load just its styles.
import 'element-plus/es/components/message/style/css'
import './style.css'
import './assets/game.css'
import App from './App.vue'
import router from './router'
import { i18n } from './i18n'

// ── Mock mode ─────────────────────────────────────────────────────────────────
// Controlled by VITE_MOCK in .env.development.
// Remove this block (and src/mocks/) when the real backend is ready.
if (import.meta.env.VITE_MOCK === 'true') {
  const { setupMocks } = await import('./mocks')
  setupMocks()
}

const app = createApp(App)

app.use(createPinia())
app.use(router)
app.use(i18n)

app.mount('#app')
