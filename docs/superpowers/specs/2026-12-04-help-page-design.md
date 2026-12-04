# 功能介紹 page (/help) — design

Date: 2026-12-04. Status: approved by the owner 2026-12-04 (prototype, approach A, numbers from backend, grilling Q1–Q17).
Prototype: https://claude.ai/artifact/HdNDxNRUpFzzzch8DdiznD

## Intent

The game has many settings and paid features. Many hosts do not know what they do.
A help page shows each feature with a real game screenshot and one short sentence.
It must be readable without login.

## Goals

- One page, `/help`, nine fold-out sections (order fixed by the owner):
  1 快速開始 · 2 房間設置 · 3 角色規則 · 4 遊戲流程 · 5 金幣與戰績分 ·
  6 點將卡 · 道具 · 7 充值 · 8 退回 · 退款 · 9 常見問題.
- Each idea = one screenshot (or none) + one sentence. Few words.
- Emphasis by font and colour: feature names in bold serif, limits/warnings in `--red`,
  prices in `--gold` serif, refunds in `--green`.
- The perk refund rule is marked clearly, as in the prototype: a red seal box
  「沒生效，金幣全額退回」 with the cases listed, under 點將卡 and under 首夜免死.
- Readable without login.

## Non-goals

- No new game feature, no rule change.
- No video, no animation, no live demo of the game.
- `/demo` is not used (it will be retired).
- No English text in this PR (see Decisions).

## Anti-goals

- Long paragraphs. If a section reads like a manual, it failed.
- A price or rule on the page that differs from the game.

## Approaches considered

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | Screenshots taken automatically from the mock-mode frontend by a Playwright script; page = images + short lines | Looks exactly like the game; simple page. Images go stale; rerun the script after UI changes |
| B | Render live game components with fixture data (like `/demo`) | Always current, but couples the help page to every component; account/payment screens hard to fake |
| C | Mix of A and B | Two methods to maintain |

The owner chose A.

## Decisions

Owner decisions:
- Approach A. Prototype layout, sections, emphasis and the red refund seal approved.
- Page is a sibling of 我的帳戶, not inside it.

All items below were confirmed by the owner in a grilling session on 2026-12-04.

1. **Route** `/help`, lazy-loaded `HelpView.vue`, no `requiresAuth`.
2. **Entry**: a「?」button in the lobby top-right, next to ☰, visible to everyone
   (☰ itself stays login-only). Also one link at the top of `/account`.
3. **Language**: Traditional Chinese only (the game's default). The page copy lives
   in a zh-only content file `frontend/src/views/help/helpContent.ts`, not in the
   i18n catalogs: `i18nParity.test.ts` requires en and zh to hold the same keys.
   Only the short UI label for the「?」entry points (`common.help`) goes in both
   catalogs. The help page shows Chinese in English mode until a later PR
   translates it. Screenshots are taken in zh.
4. **Numbers from the backend** (owner chose this, 2026-12-04): one new public
   endpoint `GET /api/help/facts` (`permitAll`, GET only, no user data) returns
   - every active perk with `perkCode`, `name`, `priceCredits`, role-pick cards
     included (read from the `perks` table; `PerkService.catalog()` stays as it is,
     because the room perk panel relies on it hiding role picks);
   - the reward rules from `RewardBreakdown.catalog(rewardProperties)` (the same
     list `/api/rewards/rules` serves after login);
   - the self-refund limits from `application.yml`: `self-refund-days` (14),
     `self-refund-window-days` (30), `self-refund-max-per-window` (1).
   `JwtFilter.shouldNotFilter` skips this path, so an expired token on a public page
   does not return 401 (which would log the visitor out and send them to the lobby).
   The page fills prices, rewards and refund days from it, so a change in the DB or
   yml shows on the page. If the call fails, number blocks are hidden and the rest of
   the page still shows. Top-up pack prices are not listed; section 7 says to see the
   top-up screen.
5. **Role rules**: section 3 lists the role names as chips. A tap opens the existing
   `RoleCardSheet` — the same text the game shows. No role screenshots.
6. **Screenshots**: `frontend/scripts/help-screenshots.mjs` starts from a running
   mock-mode dev server, viewport 417 px, deviceScaleFactor 2, locale zh-TW, hides
   the version badge, writes element screenshots, converts them to WebP and puts
   them in `frontend/public/help/`. Images use `loading="lazy"`. Script uses
   Playwright's own waits (no fixed sleeps). Rerun by hand after a UI change; no CI
   screenshot diff. `CLAUDE.md` (UI section) gets one line: "changed a screen shown
   on /help? rerun `scripts/help-screenshots.mjs`" (the repo has no PR template).
7. **Mock data**: numbers in mock data match production (perk prices, active
   packs only), so screenshots show real values. Page text numbers come from
   `/api/help/facts` and are the authority. Add any missing state the screenshots
   need (mock orders for section 8 already exist).
8. **混血兒** is on main (#215): its role chip and its 點將卡 price are included.
9. **In-game help links**: a small「?」in two places only — the create-room settings
   (→ `/help#settings`) and the room 點將卡 panel (→ `/help#perks`). Both open in a
   **new tab** (`target="_blank"`): leaving RoomView disconnects STOMP, and leaving
   create-room loses unsaved settings.
10. **Fold-out**: all nine sections start closed. A TOC tap or a `#section` hash
    opens only that section and scrolls to it.
11. **Back button**: `router.back()` if there is history, otherwise go to the lobby.
12. **Cache**: `/api/help/facts` sends `Cache-Control: public, max-age=300`. No rate
    limit.
13. **Section 4** screenshots use the host's view (host buttons visible), one per phase.
14. **Section 5 tasks**: one line, 單局任務 → 戰績分 (not coins). No per-task numbers.
    Confirmed in code: `GameTasks` pays 戰績分 only.
15. **Section 7**: screenshots of the pack list and terms consent only; the Stripe
    page is one sentence, no screenshot.
16. **Colour**: light only, like the game (the app has no dark mode).
17. **One PR** for backend endpoint + page, branch `feat/help-page`.

## Content per section (sentences are final in the build, short form here)

1. 快速開始 — lobby (create / room code) → invite → seat → ready → host starts.
2. 房間設置 — one cropped row per toggle (警長競選, 警長發言順序, 女巫自救, 空刀, 空守,
   道具, 勝利條件) with 開/關 tags + one line each; 選擇角色 page with the exclusion toast.
3. 角色規則 — role chips → `RoleCardSheet`.
4. 遊戲流程 — night → sheriff election → reveal → vote → badge handover →
   host declare-out → result & review. One screenshot per phase.
5. 金幣與戰績分 — 戰績分 ≠ 金幣; how coins are earned, one line per reward rule from
   `/api/help/facts` (base: pick one of win / participation / wolf survival;
   bonuses stack: sheriff, wolf vote); 單局任務 → 戰績分 (decision 14); account
   balance screenshot.
6. 點將卡 · 道具 — role-pick panel; must choose before ready; 「不使用」 is free;
   price grid; draw when over-subscribed; credits frozen, charged only on effect;
   red seal (沒抽中 / 遊戲取消 / 房間沒開局); 首夜免死 + red seal (沒被刀 / 被救 /
   拿到狼人); account 道具 records, 「已退還」 = credits back.
7. 充值 — packs → accept terms → pay → back in game, balance up → receipt in
   充值記錄. Guests cannot top up.
8. 退回 · 退款 — two kinds: credits back (automatic) vs money back (self refund:
   steps; not if credits spent; once per 30 days; locked while pending; 5–10
   business days; only within 14 days of payment — 14 / 30 / 1 come from
   `/api/help/facts`). Screenshots of 充值記錄 and the confirm box.
9. 常見問題 — no sound (tap screen, check Bluetooth), reconnect, add to home screen.

## Constraints

- Style C Ink & Paper tokens and fonts; mobile-first at 417 px; touch targets ≥ 44 px
  for the fold-out headers.
- Frontend shows data only; prices come from the backend.
- E2E rules: `getByTestId`, no fixed sleeps.

## Verification

- Unit test: `HelpView` renders nine sections; number blocks hidden on fetch failure.
- Backend test: `GET /api/help/facts` returns 200 without a token, includes the
  role-pick prices, the reward rules and the refund limits; `/api/perks/my` still 401.
- Mocked E2E (runs in the existing mocked job automatically): logged-out visitor →
  lobby「?」→ `/help#perks` opens section 6 → red refund seal visible.
- No real-backend E2E (the page changes no game state).
- Prototype check (CLAUDE.md): production build vs prototype at desktop and phone
  width; report a short table.

## Left to the builder

Exact sentence wording (one idea each, prototype style), icon choice, image format
(PNG or WebP), test file names.
