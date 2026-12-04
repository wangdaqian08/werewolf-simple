# 功能介紹 page (/help) — design

Date: 2026-12-04. Status: prototype approved by the owner; numbers-from-backend (A) chosen; this document waits for approval.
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

Calls made by the builder (owner may correct):
1. **Route** `/help`, lazy-loaded `HelpView.vue`, no `requiresAuth`.
2. **Entry**: a「?」button in the lobby top-right, next to ☰, visible to everyone
   (☰ itself stays login-only). Also one link at the top of `/account`.
3. **Language**: Traditional Chinese only (the game's default). Text lives in
   `zh.ts` under `help.*`. `en.ts` gets no keys now; the help page shows Chinese
   in English mode until a later PR translates it. Screenshots are taken in zh.
4. **Numbers from the backend** (owner chose this, 2026-12-04): one new public
   endpoint `GET /api/help/facts` (`permitAll`, GET only, no user data) returns
   - every active perk with `perkCode`, `name`, `priceCredits`, role-pick cards
     included (read from the `perks` table; `PerkService.catalog()` stays as it is,
     because the room perk panel relies on it hiding role picks);
   - the reward rules from `RewardBreakdown.catalog(rewardProperties)` (the same
     list `/api/rewards/rules` serves after login);
   - the self-refund limits from `application.yml`: `self-refund-days` (14),
     `self-refund-window-days` (30), `self-refund-max-per-window` (1).
   The page fills prices, rewards and refund days from it, so a change in the DB or
   yml shows on the page. If the call fails, number blocks are hidden and the rest of
   the page still shows. Top-up pack prices are not listed; section 7 says to see the
   top-up screen.
5. **Role rules**: section 3 lists the role names as chips. A tap opens the existing
   `RoleCardSheet` — the same text the game shows. No role screenshots.
6. **Screenshots**: `frontend/scripts/help-screenshots.mjs` starts from a running
   mock-mode dev server, viewport 417 px, deviceScaleFactor 2, locale zh-TW, hides
   the version badge, and writes element screenshots to `frontend/public/help/`.
   Script uses Playwright's own waits (no fixed sleeps). Command documented in the
   script header and in the PR.
7. **Mock data**: add what the screenshots need (one paid order for the refund
   screenshot in section 8; any other missing state found while scripting).
8. **混血兒** is on main (#215): its role chip and its 點將卡 price are included.

## Content per section (sentences are final in the build, short form here)

1. 快速開始 — lobby (create / room code) → invite → seat → ready → host starts.
2. 房間設置 — one cropped row per toggle (警長競選, 警長發言順序, 女巫自救, 空刀, 空守,
   道具, 勝利條件) with 開/關 tags + one line each; 選擇角色 page with the exclusion toast.
3. 角色規則 — role chips → `RoleCardSheet`.
4. 遊戲流程 — night → sheriff election → reveal → vote → badge handover →
   host declare-out → result & review. One screenshot per phase.
5. 金幣與戰績分 — 戰績分 ≠ 金幣; how coins are earned, one line per reward rule from
   `/api/help/facts` (base: pick one of win / participation / wolf survival;
   bonuses stack: sheriff, wolf vote); 單局任務 mentioned (builder confirms in code
   whether a task pays coins; no number if it does not); account balance screenshot.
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
- Mocked E2E: logged-out visitor opens `/help` from the lobby「?」button; sections
  open; refund seal visible in section 6.
- Prototype check (CLAUDE.md): production build vs prototype at desktop and phone
  width; report a short table.

## Left to the builder

Exact sentence wording (one idea each, prototype style), icon choice, image format
(PNG or WebP), test file names.
