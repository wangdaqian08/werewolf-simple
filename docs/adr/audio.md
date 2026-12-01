# Audio

Audio files are served by the backend from `backend/src/main/resources/static/audio/`
(accessible as `/audio/<filename>.mp3`). The architecture is **server-authoritative**:
the backend computes which files to play and broadcasts an `AudioSequence` STOMP
event; the frontend's job is purely to play whatever the server told it to play.

## Architecture (server-authoritative)

```
Backend                                   Frontend
─────────                                 ──────────
NightOrchestrator / GamePhasePipeline /
SheriffService construct an AudioSequence
        │
        ▼
StompPublisher.broadcastGame              [stomp] AudioSequence event
  ├─ side-effects into AudioReplayCache   ────────────────────────────►
  └─ /topic/game/{gameId}                                              │
                                                                       ▼
                                                         gameStore.state.audioSequence
                                                                       │
                                                                       ▼
                                                         useAudioService watcher
                                                                       │
                                                                       ▼
                                                         audioService.playSequential
                                                         (HTMLAudioElement queue)
```

The frontend never decides "what to play" — it dedups by `AudioSequence.id`
(useAudioService `playedIds` Set, capped at 50) and plays the supplied file list.
A second watcher on `audioReplayBuffer` (see below) handles reconnect recovery
through the same `tryPlay` gate, so the live STOMP path and the HTTP recovery
path share one dedup.

### Reconnect recovery (`AudioReplayCache`)

Spring's `SimpleBroker` is fire-and-forget — broadcasts to a momentarily-offline
subscriber are dropped on the wire. STOMP-JS auto-reconnects after
`reconnectDelay: 3000` ms, so any AudioSequence broadcast during the disconnect
window would otherwise be permanently lost (background-tab heartbeat throttling
on macOS Spaces / mobile background is the typical trigger).

`AudioReplayCache` (in `backend/src/main/kotlin/com/werewolf/audio/`) keeps a
small per-game ring buffer (default 8 frames) of recent broadcasts.
`StompPublisher.broadcastGame` side-effects into the cache for every
`DomainEvent.AudioSequence` and clears it on `DomainEvent.GameOver`.
`GameService.getGameState` surfaces both fields:

- `audioSequence` — most recent (legacy single-field contract)
- `audioReplayBuffer` — full ring (recovery path)

On reconnect, `GameView.refreshState()` picks up the buffer; the frontend's
`useAudioService` iterates each entry through the same dedup gate as live
events, so missed cues replay and already-played ones skip.

## Trigger Map (role narration + transition cues)

Computed by `AudioService.kt` (`calculatePhaseTransition`,
`calculateNightSubPhaseTransition`) and by per-cue `broadcastAudio` calls in
`NightOrchestrator.nightRoleLoop`.

| Event / sub-phase                                      | File(s)                                  |
|--------------------------------------------------------|------------------------------------------|
| Enter `NIGHT` (any night)                              | `goes_dark_close_eyes.mp3`, `wolf_howl.mp3` |
| `MIXED_BLOOD_PICK` opens (night 1 only, first turn)    | `mixed_blood_open_eyes.mp3`              |
| `MIXED_BLOOD_PICK` close                               | `mixed_blood_close_eyes.mp3`             |
| `GARGOYLE_PICK` opens (next turn, when on the board)   | `gargoyle_open_eyes.mp3`                 |
| `GARGOYLE_RESULT` close (after the gargoyle confirms)  | `gargoyle_close_eyes.mp3`                |
| `WEREWOLF_PICK` opens                                  | `wolf_open_eyes.mp3`                     |
| `WEREWOLF_PICK` → `SEER_PICK` close                    | `wolf_close_eyes.mp3`                    |
| `WOLF_BEAUTY_PICK` opens (after wolves, when on board) | `wolf_beauty_open_eyes.mp3`              |
| `WOLF_BEAUTY_PICK` close                               | `wolf_beauty_close_eyes.mp3`             |
| `SEER_PICK` opens                                      | `seer_open_eyes.mp3`                     |
| `SEER_RESULT` close (after seer confirms)              | `seer_close_eyes.mp3`                    |
| `WITCH_ACT` opens                                      | `witch_open_eyes.mp3`                    |
| `WITCH_ACT` close                                      | `witch_close_eyes.mp3`                   |
| `GUARD_PICK` opens                                     | `guard_open_eyes.mp3`                    |
| `GUARD_PICK` close                                     | `guard_close_eyes.mp3`                   |
| `NIGHT` → `DAY_DISCUSSION/RESULT_HIDDEN` (Day 2+)      | `rooster_crowing.mp3`, `day_time.mp3`    |
| `NIGHT` → `SHERIFF_ELECTION/SIGNUP` (Variant B Day 1)  | `rooster_crowing.mp3`, `day_time.mp3` (delayed by `sheriffMorningCueDelayMs`) |

Dead roles still receive the same open-eyes → delay → close-eyes sequence (see
ADR-010 Dead-Role Information Hiding). Audio is identical whether the role
player is alive or dead.

## Generating narration files

All spoken narration (`*_open_eyes`, `*_close_eyes`, `goes_dark_close_eyes`,
`day_time`) is generated on https://ttsmaker.com/ with the voice
**1506-AI 阿乐**. Use the same site and voice for every new line so the
narrator never changes mid-game.

- Text: the short phrase only, e.g. `机械狼请睁眼` / `机械狼请闭眼`. The
  existing clips are 2.1–2.3 s; on-screen prompts carry the instructions.
- Format: 24000 Hz, mono, 48 kbps MP3.
- Loudness: match the existing clips — integrated ≈ −14.8 LUFS (the set spans −14.1 to −15.0),
  true peak no higher than about −1.3 dBFS. Raw ttsmaker output is about −23.5 LUFS. `loudnorm` cannot do it alone: on clips
  under 3 s it falls back to linear gain and stops at the peak limit (≈ −19 LUFS). Raise the gain
  and limit the peaks instead, adjusting `G` until `I` reads −14.8 (G was 9.6–9.9 dB for the
  石像鬼 / 狼美人 clips, 2026-11-19):

  ```bash
  ffmpeg -i in.mp3 -af "volume=${G}dB,alimiter=limit=0.841:attack=2:release=40:level=false" \
    -ar 24000 -ac 1 -b:a 48k out.mp3
  ffmpeg -i out.mp3 -af "volumedetect,ebur128=peak=true" -f null - 2>&1 | grep -E "I:|Peak:|volume"  # check
  ```

- Put the file in `backend/src/main/resources/static/audio/` under the exact
  name the role's `AudioConfig` uses.
- File names and scripts for future roles: [narration-scripts.md](../narration-scripts.md).

## Background music (BGM)

Optional looping music per room, picked by the host on the create-room screen
and persisted inside the room's `GameConfig` JSONB column. Tracks are scanned
from `backend/src/main/resources/static/audio/bgm/` at startup
(`AudioTracksController`, 60 s TTL cache).

The BGM lifecycle is driven by frontend watchers in `useAudioService`:

| Watcher source                          | Action                                   |
|-----------------------------------------|------------------------------------------|
| `gameStore.state.phase === 'NIGHT'`     | `audioService.startBgm(track)`           |
| Any other phase                         | `audioService.stopBgm()`                 |
| `nightPhase.subPhase` ∈ HIGH_VOL_NIGHT_SUBPHASES | `setBgmLevel('HIGH')` (1.0×)     |
| Any other sub-phase                     | `setBgmLevel('LOW')` (0.45×)             |
| Narration queue active                  | `duckBgm()` (0.15×)                      |

Volume modulation is a 150 ms `requestAnimationFrame` tween on
`HTMLAudioElement.volume`. The earlier Web-Audio routing
(`createMediaElementSource → GainNode`) was replaced because
`AudioContext.resume()` is async and was not awaited before `play()`, leaving
the FIRST night silent. See PR #95 for the full rationale.

## Frontend usage

```ts
const { setVolume, getVolume, setBgmVolume, getBgmVolume, toggleMute, isMuted } =
  useAudioService()
setVolume(0.5)              // narration volume, 0–1
setBgmVolume(0.5)           // BGM base volume, 0–1, persisted to localStorage
const muted = toggleMute()  // also persisted
```

The `VolumeControl.vue` component wraps these and is rendered in the room +
game views.
