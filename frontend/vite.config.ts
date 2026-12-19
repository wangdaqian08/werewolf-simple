import {defineConfig} from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import {fileURLToPath, URL} from 'node:url'
import {execSync} from 'node:child_process'
import {pickAppVersion} from './src/utils/appVersion'

// Local `git describe`, or undefined when git/.git is unavailable (e.g. inside a
// container build). Container builds get the version from APP_VERSION instead.
function gitDescribe(): string | undefined {
    try {
        return execSync('git describe --tags --abbrev=0', {
            stdio: ['ignore', 'pipe', 'ignore'],
        }).toString().trim()
    } catch {
        return undefined
    }
}

// The real-E2E stack sets this (e2e/real/helpers/e2e-env.ts); dev uses 8080.
const backendPort = process.env.E2E_BACKEND_PORT ?? '8080'

export default defineConfig({
    // A lane (scripts/e2e-lane.sh) keeps its own dependency cache: two dev servers that
    // share node_modules/.vite reload each other's pages while they optimize.
    cacheDir: process.env.E2E_VITE_CACHE_DIR,
    plugins: [
        vue(),
        tailwindcss(),
    ],
    resolve: {
        alias: {
            '@': fileURLToPath(new URL('./src', import.meta.url)),
        },
    },
    define: {
        __APP_VERSION__: JSON.stringify(pickAppVersion(process.env.APP_VERSION, gitDescribe())),
    },
    server: {
        // Vite full-reloads every open page when an .html file under its root
        // changes; a Playwright report written here mid-run reloads the pages
        // of any other suite still running against this dev server.
        watch: { ignored: ['**/playwright-report/**', '**/test-results/**'] },
        proxy: {
            '/api': `http://localhost:${backendPort}`,
            '/ws': {
                target: `ws://localhost:${backendPort}`,
                ws: true,
            },
            '/audio': `http://localhost:${backendPort}`,
        },
    },
})
