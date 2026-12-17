# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

This is a **Werewolf (狼人杀) mobile-web game** targeting mobile Safari and Chrome, built with **Vue 3 + TypeScript** (
frontend) and **Spring Boot 4** (backend). The design resolution is 417x614 (portrait mode for mobile).

## Tech Stack

### Frontend

- **Vue 3 + TypeScript + Vite** — HTML-first templates, Composition API, fast builds
- **Tailwind CSS** — utility-first styling, no custom CSS files needed
- **Element Plus** — Vue 3 UI component library (mobile-friendly, Chinese-origin)
- **vue-router** — page navigation (Lobby, Room, Game, Result views)
- **Pinia** — state management (replaces Vuex; simpler, type-safe)
- **axios** — HTTP client for REST API calls
- **@stomp/stompjs** — WebSocket client, pairs directly with Spring's STOMP broker

### Backend

- **Spring Boot 4 (Java 25)** — REST + WebSocket (STOMP)
- **Spring Data JPA + PostgreSQL** — persistence (Flyway migrations)
- **Spring Security + JWT** — stateless auth (nickname-based for MVP)
- **spring-boot-starter-websocket** — built-in STOMP broker

### Deployment

 ```
 [ Mobile Browser ]
        |
     [ Nginx ]
     /       \
 [Vue static] [Spring Boot :8080]
               /api/*  →  REST
               /ws/*   →  WebSocket proxy
 ```

- Nginx serves `frontend/dist/` as static files
- Nginx reverse-proxies `/api` and `/ws` to Spring Boot on port 8080
- Spring Boot runs as a systemd service or Docker container
- SSL via Let's Encrypt (required — mobile Safari blocks `ws://`, must use `wss://`)

## Project Structure

 ```
 werewolf-simple/
 ├── frontend/                   # Vue 3 app
 │   ├── src/
 │   │   ├── views/              # Pages: Lobby, Room, Game, Result
 │   │   ├── components/         # Reusable UI components
 │   │   ├── services/           # axios HTTP calls + STOMP subscriptions
 │   │   ├── stores/             # Pinia stores (user, room, game state)
 │   │   └── types/              # TypeScript interfaces (mirror backend DTOs)
 │   ├── package.json
 │   └── vite.config.ts
 │
 └── backend/                    # Spring Boot app
     └── src/main/java/
         ├── controller/         # REST controllers + WebSocket message handlers
         ├── service/            # Game logic (server-authoritative)
         ├── model/              # JPA entities
         ├── dto/                # Request/Response DTOs
         ├── config/             # WebSocket config, Security config
         └── websocket/          # STOMP event publishers
 ```

## Architecture Philosophy

This project follows a **server-authoritative client-server architecture**:

- **Vue 3 Frontend**: Handles UI rendering, animations, user interactions, and presentation logic only
- **Spring Boot Backend**: Manages authentication, room management, game rules, and data persistence
- **Communication**: REST HTTP for stateless operations + WebSocket (STOMP) for real-time game events

**Critical**: The frontend should NEVER implement game logic. All game state, rule validation, and business decisions
must be handled by the backend API.

## Communication Protocol

### Two-protocol strategy

| Protocol          | Used For                                    | Why                      |
|-------------------|---------------------------------------------|--------------------------|
| REST HTTP (axios) | Login, create room, join room, leave room   | Stateless, simple        |
| WebSocket + STOMP | Real-time game events, phase changes, votes | Full-duplex, server-push |

### STOMP Topic Design

 ```
 /topic/room/{roomId}       → room state updates (player join/leave, ready status)
 /topic/game/{gameId}       → public game events (phase change, vote results, deaths)
 /user/queue/private        → private messages (your role, werewolf night channel)
 /app/game/action           → client → server game actions (vote, skill use)
 ```

## Authentication (MVP)

Player enters a nickname → backend generates a JWT with `userId` + `nickname`. No password or email required for MVP.
JWT is sent as `Authorization: Bearer <token>` on all HTTP requests and as a STOMP connect header for WebSocket auth.

## Layer Responsibilities

### Network/Service Layer (`src/services/`)

- **userService**: Login (nickname → JWT), logout, get profile
- **roomService**: Create room, join room, leave room, get room list
- **gameService**: Send game actions, subscribe to STOMP topics
- Services call backend API and return typed data. No business logic here.

### Store Layer (`src/stores/`)

- **userStore**: Session JWT, nickname, userId
- **roomStore**: Current room info, player list, ready states
- **gameStore**: Game phase, public events, player states received from backend

### View/Component Layer (`src/views/`, `src/components/`)

Pure presentation:

- Renders data from stores
- Handles user input and calls services
- Animations and visual effects
- NO business logic or game rules

## Backend API Contract

 ```
 // User APIs
 POST   /api/user/login           // nickname → returns JWT
 GET    /api/user/profile         // get current user info
 POST   /api/user/logout          // invalidate session
 
 // Room APIs
 POST   /api/room/create          // create new room → returns roomCode
 POST   /api/room/join            // join by roomCode → returns room info
 POST   /api/room/leave           // leave current room
 GET    /api/room/{roomId}        // get room details
 GET    /api/room/list            // list available rooms
 
 // Game APIs
 POST   /api/game/action          // perform game action (vote, skill, etc.)
 GET    /api/game/state           // get current game state
 
 // WebSocket (STOMP)
 WS     /ws                       // STOMP endpoint
 ```

## Room Management Flow

1. **Create Room**: User clicks "Create Room" → `roomService.createRoom()` → backend returns room code → navigate to
   Room view
2. **Join Room**: User enters room code → `roomService.joinRoom(roomCode)` → backend validates, returns room info and
   seat → update UI
3. **Room State Sync**: WebSocket STOMP connection established after joining; backend pushes updates to
   `/topic/room/{roomId}`
4. **Leave Room**: `roomService.leaveRoom()` → backend notifies others → disconnect STOMP, return to Lobby

## Frontend-Backend Separation Principles

### Frontend Responsibilities

**Should do**:
- Render UI and animations
- Handle user input (clicks, touches)
- Display data received from backend
- Play sound effects and visual effects
- Scene transitions and navigation

**Should NOT do**:
- Validate game rules (e.g., "can this player vote?")
- Store sensitive data (e.g., other players' hidden roles)
- Calculate game outcomes (e.g., "who wins?")
- Manage room state independently
- Perform user authentication logic

### Backend Responsibilities

- Validate all game actions
- Enforce game rules
- Manage room state and player sessions
- Store and retrieve persistent data
- Handle authentication and authorization
- Detect cheating and enforce fair play
- Generate random events (role assignment, etc.)

### Data Flow Example: Player Voting

**Wrong** (client-side logic):
 ```typescript
 onVotePlayer(targetPlayer: string) {
     if (this.hasVoted) return; // Client validates — WRONG
     this.vote = targetPlayer;
 }
 ```

**Correct** (server-authoritative):
 ```typescript
 async onVotePlayer(targetPlayer: string) {
     const result = await gameService.submitVote(targetPlayer);
     if (result.success) {
         this.updateVoteUI(result.voteData); // display backend result
     } else {
         this.showError(result.message); // backend rejected
     }
 }
 ```

## UI Design Guidelines

- **Design resolution**: 417x614 (portrait orientation)
- **Safe area**: Account for device notches and navigation bars
- **Touch targets**: Minimum 88x88 pixels for buttons
- **Font sizes**: Minimum 24px for readability
- **Layouts**: Use Tailwind responsive utilities for adaptation
- Changed a screen that /help shows? Rerun frontend/scripts/help-screenshots.mjs (see its header) and commit the new public/help-img/*.webp.

### Current Style: Style C — Ink & Paper

Reference demo: `ui-demos/style-c-ink-paper.html`

| Token        | Value     | Usage                            |
|--------------|-----------|----------------------------------|
| `--bg`       | `#ede8df` | Page background (warm parchment) |
| `--paper`    | `#f5f0e8` | Surface / input background       |
| `--card`     | `#ffffff` | Card / elevated surface          |
| `--border`   | `#ccc2b0` | Borders                          |
| `--border-l` | `#ddd6c6` | Light borders                    |
| `--text`     | `#1a140c` | Primary text                     |
| `--muted`    | `#8a7a65` | Secondary text                   |
| `--red`      | `#b5251a` | Primary accent (vermillion)      |
| `--gold`     | `#a07830` | Secondary accent                 |
| `--green`    | `#2d6a3f` | Success / ready state            |
| `--ink`      | `#2a1f14` | Night phase background           |

**Typography**: `Noto Sans SC` (body) + `Noto Serif SC` (headings, role names, timer)

**Button conventions**:

- `btn-primary` — red fill, white text (main actions)
- `btn-secondary` — parchment fill, muted border (cancel/skip)
- `btn-gold` — gold fill (ready/confirm)
- `btn-success` — green fill (save/heal)
- `btn-danger` — red fill (vote/poison)
- `btn-outline` — transparent, muted border (passive)

**Night phase** inverts to `--ink` (`#2a1f14`) background with paper-white text — no separate component needed, just
swap the screen background.

**To switch styles**: swap the CSS variable values and font imports. Reference demos are in `ui-demos/`. Style A (
glassmorphism blue) is `ui-demos/style-a-glassmorphism.html`.

## Development Roadmap

### Phase 1 — Infrastructure (complete first)

1. Vite project scaffold with Vue 3 + TypeScript + Tailwind + Element Plus
2. axios HTTP client with JWT interceptor
3. STOMP WebSocket client wrapper
4. Pinia stores (user, room, game)

### Phase 2 — Core Views

1. Lobby view (nickname login, create/join room)
2. Room view (player list, ready toggle, start game)
3. Game view (phase display, action buttons, event log)
4. Result view (game outcome, roles revealed)

### Phase 3 — Game Logic Integration

1. All game actions routed through backend API
2. Real-time game events via STOMP subscriptions
3. Private role channel via `/user/queue/private`

### Phase 4 — Polish & Deployment

1. Nginx config + SSL (Let's Encrypt)
2. Mobile Safari/Chrome testing
3. Error handling, reconnection logic
4. Performance optimization

## Critical Architecture Principles (Summary)

### 1. Server-Authoritative Design

- All game logic executes on the backend
- Frontend is a "dumb client" that displays state and sends user actions
- Backend validates every action before changing state

### 2. Layer Separation
 ```
 ┌─────────────────────────────────────┐
 │  View/Component Layer (views/)      │  → User interactions
 ├─────────────────────────────────────┤
 │  Service Layer (services/)          │  → API abstractions
 ├─────────────────────────────────────┤
 │  Store Layer (stores/)              │  → State management (Pinia)
 └─────────────────────────────────────┘
          ↕  REST + STOMP WebSocket
 ┌─────────────────────────────────────┐
 │  Spring Boot Backend                │  → Business logic
 └─────────────────────────────────────┘
 ```

### 3. Common Mistakes to Avoid

- Don't implement game rules in TypeScript — call backend API instead
- Don't store sensitive data (roles, other players' state) in frontend
- Don't validate user actions client-side — send to backend for authoritative validation
- Don't calculate game outcomes in UI code — receive computed results from backend

### 4. When Implementing New Features

1. **Is this just UI?** → Implement in frontend
2. **Does this involve game rules?** → Backend API required
3. **Does this change game state?** → Must go through backend
4. **Is this sensitive data?** → Never store in frontend

If in doubt, default to backend implementation.
 
---

**Remember**: This is a mobile-web game for real multiplayer gameplay. A robust client-server architecture is essential
for security, fairness, and scalability.
 
---

## Behavioral Guidelines (Karpathy)

Behavioral guidelines to reduce common LLM coding mistakes, derived from [Andrej Karpathy's observations](https://x.com/karpathy/status/2015883857489522876) on LLM coding pitfalls. Source: [forrestchang/andrej-karpathy-skills](https://github.com/forrestchang/andrej-karpathy-skills).

**Tradeoff:** These guidelines bias toward caution over speed. For trivial tasks, use judgment.

### 1. Think Before Coding

**Don't assume. Don't hide confusion. Surface tradeoffs.**

Before implementing:
- State your assumptions explicitly. If uncertain, ask.
- If multiple interpretations exist, present them - don't pick silently.
- If a simpler approach exists, say so. Push back when warranted.
- If something is unclear, stop. Name what's confusing. Ask.

### 2. Simplicity First

**Minimum code that solves the problem. Nothing speculative.**

- No features beyond what was asked.
- No abstractions for single-use code.
- No "flexibility" or "configurability" that wasn't requested.
- No error handling for impossible scenarios.
- If you write 200 lines and it could be 50, rewrite it.

Ask yourself: "Would a senior engineer say this is overcomplicated?" If yes, simplify.

### 3. Surgical Changes

**Touch only what you must. Clean up only your own mess.**

When editing existing code:
- Don't "improve" adjacent code, comments, or formatting.
- Don't refactor things that aren't broken.
- Match existing style, even if you'd do it differently.
- If you notice unrelated dead code, mention it - don't delete it.

When your changes create orphans:
- Remove imports/variables/functions that YOUR changes made unused.
- Don't remove pre-existing dead code unless asked.

The test: Every changed line should trace directly to the user's request.

### 4. Goal-Driven Execution

**Define success criteria. Loop until verified.**

Transform tasks into verifiable goals:
- "Add validation" → "Write tests for invalid inputs, then make them pass"
- "Fix the bug" → "Write a test that reproduces it, then make it pass"
- "Refactor X" → "Ensure tests pass before and after"

For multi-step tasks, state a brief plan:
```
1. [Step] → verify: [check]
2. [Step] → verify: [check]
3. [Step] → verify: [check]
```

Strong success criteria let you loop independently. Weak criteria ("make it work") require constant clarification.

## E2E tests: no fixed sleeps

A test may never wait for a guessed amount of time. `page.waitForTimeout(N)`, `new Promise(r => setTimeout(r, N))` and any "sleep then check" are banned in `frontend/e2e/**` and enforced in CI (`npx eslint -c eslint.e2e-waits.config.js e2e`, job "Lint & Test"). A sleep passes on a fast machine and fails on CI (~2× slower), and it hides the bug it was waiting around.

Wait for the thing the next step needs:

- backend phase / sub-phase: `waitForPhaseIn`, `waitForNightSubPhase`, `waitForDaySubPhase`, `waitForVotingSubPhase`, `waitForDayRevealed` (`e2e/real/helpers/state-polling.ts`)
- the browser having rendered it: `waitForUiSubPhase(page, sub)`, `verifyAllBrowsersPhase`, `locator.waitFor()`, `expect(locator).toBeVisible()`
- a backend log line: `waitForBackendLog`
- anything else: `waitForCondition(predicate)` or `expect.poll`

`locator.isVisible()` never waits (its `timeout` option is ignored) — use it only for a probe after a `waitFor`, never as the gate. The only poll intervals are inside `waitForCondition` and `waitForBackendLog`; a new helper builds on them. See the `write-real-e2e-test` skill.

## Backend configuration values live in application.yml

Tunable values — limits, timeouts, intervals, thresholds, amounts — go in `backend/src/main/resources/application.yml` under `werewolf.*`, not in Kotlin code. Reference them with no fallback default, so a missing key fails at startup instead of silently using a hidden value:

```kotlin
@Value("\${werewolf.games.abandon-after-minutes}") private val abandonAfterMinutes: Long   // right
@Value("\${werewolf.games.abandon-after-minutes:120}") private val abandonAfterMinutes: Long // wrong: value hidden in code
```

When a key's meaning or unit is not obvious from its name, add one short comment above it in the yml (e.g. `# How often to check (10 min)`). Profile files (`application-e2e.yml`, test `application-test.yml`) override only what differs.

## Failure table

Mandatory for every change to code that has **async calls and local state** (a component that loads and saves, a timer, a debounce, an optimistic update), for a parent that keeps state from its children's events, and for every path that takes money or can be called by two callers at once.

1. **Before you write code**, open `docs/failure-table.md` and find the unit. If it is not there, add it. Read the caller first: how and when is the unit created, keyed and torn down (for example, `GameView` rebuilds `DayPhase` on every sub-phase change).
2. State the unit's rule in one sentence above its table. Give the unit at least one row for each of the six kinds: `fails` (the call fails); `slow`; `order` (answers or writes out of order); `teardown` (the owner goes away in the middle); `two-at-once`; `wrong-caller` (wrong caller or wrong moment). A kind that cannot happen gets a row `N/A — reason`.
3. Each row names the test that proves it, as `` `file › test name` ``. Only the owner accepts a failure case: a row the owner decided to leave is `ACCEPTED (owner YYYY-MM-DD) — reason`. A gap nobody has decided is `OPEN — needs the owner: reason`; list the open rows in your report and ask.
4. **After the change**, update the table in the same commit: new cases get rows, removed behaviour loses its rows, renamed tests are renamed there too. A table that is behind the code is a defect.
5. When a review or a bug finds a case the table does not have, add the row first, then the test, then the fix. Fix the unit's rule, and check its sibling paths, not only the reported line.

`frontend/src/__tests__/failureTable.test.ts` fails when a row has no valid proof, when a named test is not declared, or when a unit misses one of the six kinds. It cannot tell whether a row is true; that is what rule 3 of "Test-driven development" is for. A new value in an existing family (a perk code, a role, a phase, an action type) also needs a search of every switch, filter and endpoint on that family before the first line of code.

## Linked changes

A button, a label or a behaviour is never alone. Before you change one, find what it is linked to, and change the linked places in the same commit. A change made in one place only is not done.

Trace these links first, and say in your report which ones you found and what you did with each:

1. **What opens it and what it opens**: the control, the page or sheet it leads to, the way back, and the state it leaves behind (a count, a mark, a title).
2. **The same control in other places**: other phases, pages and components that show it (the day, voting and sheriff headers; the room and the game). Either change them too, or show with a measurement or a screenshot why one is left as it is.
3. **The same thing under another name**: the name in the UI, in both locales, on the `/help` page, in the account history, in the database seed (`V*.sql`, `E2ePerkSeeder`), in the mock data, in the prototype. One thing has one name.
4. **State that must agree**: what one screen changes that another screen shows (unlock in one place unlocks everywhere; a balance; a list and its count).
5. **What describes it**: tests, help text, help screenshots, the failure table, the pull request text.

Find links by reading and searching (the old text, the test id, the class, the key), not from memory. Each unit in `docs/failure-table.md` lists its links under "Links"; keep that list current like the table. The report of the links you traced goes in your answer to the owner and, for a pull request, in a "Links" section of its text.

## Test-driven development

All feature work and bug fixes are done test first:

1. Write the test from the failure table row or the requirement. Run it and **see it fail for the right reason**.
2. Write the least code that makes it pass.
3. A test that was green the first time it ran has proved nothing yet (it may describe behaviour that already existed). **Break the code on purpose once, watch that test go red, and restore the code.** Do the same for every proof you add to the failure table.
4. Run the whole suite, then tidy.

A fix with no test that failed before it is not done. In your report, say for each new test whether you saw it red before the code or by breaking the code afterwards. TDD only proves the cases you thought of; the failure table is what tells you which cases to think of, so the two rules are used together.

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

Rules:
- For codebase questions, first run `graphify query "<question>"` when graphify-out/graph.json exists. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
