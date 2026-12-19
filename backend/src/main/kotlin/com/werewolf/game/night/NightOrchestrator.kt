package com.werewolf.game.night

import com.werewolf.audio.RoleRegistry
import com.werewolf.config.GameTimingProperties
import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.phase.HardModeCounterplay
import com.werewolf.game.phase.WinCheckTrigger
import com.werewolf.game.phase.WinConditionChecker
import com.werewolf.game.role.RoleHandler
import com.werewolf.game.role.RoleRules
import com.werewolf.game.role.WerewolfHandler
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.repository.SheriffElectionRepository
import com.werewolf.service.GameContextLoader
import com.werewolf.service.Night1Immunity
import com.werewolf.service.StompPublisher
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronization.STATUS_COMMITTED
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

@Service
class NightOrchestrator(
    private val handlers: List<RoleHandler>,
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val nightPhaseRepository: NightPhaseRepository,
    private val sheriffElectionRepository: SheriffElectionRepository,
    private val winConditionChecker: WinConditionChecker,
    private val stompPublisher: StompPublisher,
    private val contextLoader: GameContextLoader,
    private val audioService: com.werewolf.service.AudioService,
    private val coroutineScope: CoroutineScope,
    private val actionLogService: com.werewolf.service.ActionLogService,
    private val timing: GameTimingProperties,
    private val rewardSettlementService: com.werewolf.service.RewardSettlementService,
    private val perkService: com.werewolf.service.PerkService,
    private val nightTurnLedger: NightTurnLedger,
    @Value("\${werewolf.night-loop.max-attempts}") private val loopMaxAttempts: Int,
    @Value("\${werewolf.night-loop.retry-delay-ms}") private val loopRetryDelayMs: Long,
    // Spring Boot provides it; unit tests that build the orchestrator by hand pass none.
    private val transactionTemplate: TransactionTemplate? = null,
) {
    private val log = LoggerFactory.getLogger(NightOrchestrator::class.java)

    companion object {
        /** Default time in WAITING sub-phase before wolves open eyes (sheriff badge-handover window).
         *  Overridable via `werewolf.timing.waiting-delay-ms`. */
        private const val DEFAULT_WAITING_DELAY_MS = 5_000L
        /** Default time for night init audio (goes_dark_close_eyes ~2s + wolf_howl ~5s) to play before
         *  role audio starts. Overridable via `werewolf.timing.night-init-audio-delay-ms`. */
        private const val DEFAULT_NIGHT_INIT_AUDIO_DELAY_MS = 8_000L
        /** Default Variant-B Day-1 silence pause after guard_close_eyes finishes, before the
         *  morning cue (rooster_crowing + day_time) is broadcast. Lets the frontend audio
         *  queue drain so players hear: guard_close_eyes → brief silence → rooster.
         *  Overridable via `werewolf.timing.sheriff-morning-cue-delay-ms`. */
        private const val DEFAULT_SHERIFF_MORNING_CUE_DELAY_MS = 2_500L

        /**
         * The single source of truth for night-kill resolution. Static so
         * unit tests with a mocked orchestrator can delegate stubs here
         * instead of re-deriving the rules.
         */
        fun computeKills(nightPhase: NightPhase, immunity: Night1Immunity, players: List<GamePlayer>): List<String> {
            val kills = mutableListOf<String>()
            val shield = nightPhase.mechGuardTargetUserId // mechanical-wolf guard: absolute night immunity
            val wolfTarget = nightPhase.wolfTargetUserId
            if (wolfTarget != null && wolfTarget != shield && wolfKillLands(nightPhase)) {
                val perkSaved = nightPhase.dayNumber == 1 && wolfTarget in immunity.knife
                if (!perkSaved) {
                    kills.add(wolfTarget)
                }
            }
            val witchPoison = nightPhase.witchPoisonTargetUserId
                ?.takeUnless { nightPhase.dayNumber == 1 && it in immunity.poison }
            listOfNotNull(witchPoison, nightPhase.mechPoisonTargetUserId)
                .filter { it != shield }
                .forEach { kills.add(it) }
            // 殉情 (W9, M): no shield, guard or antidote stops it.
            RoleRules.charmVictimAtNight(nightPhase, players, kills)?.let { kills.add(it) }
            // Sorted so the dawn list never reveals which death came from which source.
            return kills.distinct().sorted()
        }

        /** Orders user ids by seat — the order every player-visible death list uses. */
        fun bySeat(userIds: List<String>, players: List<GamePlayer>): List<String> {
            val seatOf = players.associate { it.userId to it.seatIndex }
            return userIds.sortedBy { seatOf[it] ?: Int.MAX_VALUE }
        }

        /**
         * Whether the wolf attack kills its target, before the night-1 perk.
         * Exactly one save (witch antidote or guard) blocks it. Both on the same
         * target is 同守同救: the saves cancel and the target dies (奶穿).
         * Does not include the mechanical wolf's shield (`mechGuardTargetUserId`): [computeKills] applies it.
         */
        fun wolfKillLands(nightPhase: NightPhase): Boolean {
            val wolfTarget = nightPhase.wolfTargetUserId ?: return false
            val saves = listOf(nightPhase.witchAntidoteUsed, nightPhase.guardTargetUserId == wolfTarget).count { it }
            return saves != 1
        }

        /**
         * Users whose night-1 immunity perk was the DECISIVE save: a knife that would
         * otherwise land ([wolfKillLands]) or a witch poison that was blocked, and who
         * survive the night.
         * Settlement marks these CONSUMED at game end; all other holders get their card back.
         */
        fun night1PerkDecisiveSaves(nightPhase: NightPhase, immunity: Night1Immunity, players: List<GamePlayer>): Set<String> {
            if (nightPhase.dayNumber != 1) return emptySet()
            val shield = nightPhase.mechGuardTargetUserId
            val knife = nightPhase.wolfTargetUserId?.takeIf { it in immunity.knife && it != shield && wolfKillLands(nightPhase) }
            val poison = nightPhase.witchPoisonTargetUserId?.takeIf { it in immunity.poison && it != shield }
            return setOfNotNull(knife, poison) - computeKills(nightPhase, immunity, players).toSet()
        }
    }

    private val waitingDelayMs: Long get() = timing.waitingDelayMs ?: DEFAULT_WAITING_DELAY_MS
    private val nightInitAudioDelayMs: Long get() = timing.nightInitAudioDelayMs ?: DEFAULT_NIGHT_INIT_AUDIO_DELAY_MS
    private val sheriffMorningCueDelayMs: Long get() = timing.sheriffMorningCueDelayMs ?: DEFAULT_SHERIFF_MORNING_CUE_DELAY_MS

    // One active night coroutine per game.
    private val activeNightJobs = ConcurrentHashMap<Int, Job>()

    // One pending action deferred per game — unblocked by submitAction(gameId).
    private val pendingActions = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    // If submitAction fires before the coroutine has created the next deferred (race
    // between the action arriving and the role loop reaching its await), stash the
    // signal here. The next deferred created for this gameId consumes it and
    // completes immediately instead of waiting. Without this, the race would drop
    // the action and the night would hang forever.
    private val queuedActionSignals = ConcurrentHashMap<Int, Boolean>()

    // Night cues already broadcast (game, night, file): a restarted loop never plays one twice.
    private val sentNightAudio: MutableSet<Triple<Int, Int, String>> = ConcurrentHashMap.newKeySet()

    // Games whose night loop gave up after [loopMaxAttempts]; the host restarts it (HOST_RESUME_NIGHT).
    private val stalledNights: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * The roles that act on night [nightNumber] (only those present in the room); the wake order is the
     * handlers' @Order. Callers pass the night number: during night init the game row still holds the
     * previous day, so `context.game.dayNumber` would make night 2 look like night 1.
     */
    fun activeNightRoles(room: Room, nightNumber: Int): List<PlayerRole> = buildList {
        if (room.hasMixedBlood && nightNumber == 1) add(PlayerRole.MIXED_BLOOD)
        if (room.hasGargoyle) add(PlayerRole.GARGOYLE)
        add(PlayerRole.WEREWOLF)
        if (room.hasWolfBeauty) add(PlayerRole.WOLF_BEAUTY)
        if (room.hasMechanicalWolf) add(PlayerRole.MECHANICAL_WOLF)
        if (room.hasSeer) add(PlayerRole.SEER)
        if (room.hasMedium) add(PlayerRole.MEDIUM)
        if (room.hasGravekeeper) add(PlayerRole.GRAVEKEEPER)
        if (room.hasWitch) add(PlayerRole.WITCH)
        if (room.hasGuard) add(PlayerRole.GUARD)
    }

    /** Ordered list of night sub-phases for this game. */
    fun nightSequence(context: GameContext, nightNumber: Int): List<NightSubPhase> {
        val activeRoles = activeNightRoles(context.room, nightNumber)

        val sequence = handlers
            .filter { it.role in activeRoles }
            .flatMap { it.nightSubPhases() }

        log.info("[nightSequence] gameId=${context.gameId}, activeRoles=$activeRoles, sequence=$sequence")
        return sequence
    }

    fun firstSubPhase(context: GameContext, nightNumber: Int): NightSubPhase =
        nightSequence(context, nightNumber).firstOrNull() ?: NightSubPhase.WEREWOLF_PICK

    /**
     * Initialise a new night phase and transition the game to NIGHT.
     *
     * The DB setup and initial broadcast happen synchronously (within the caller's transaction).
     * The night role-loop coroutine is launched after the transaction commits, so it always
     * sees a fully-committed game state.
     */
    @Transactional
    fun initNight(gameId: Int, newDayNumber: Int, previousGuardTarget: String? = null, withWaiting: Boolean = false) {
        requireNotNull(contextLoader.load(gameId).room.config) {
            "[initNight] game=$gameId: Room.config must not be null — set GameConfig before starting night phase"
        }

        // Synchronous init: saves DB records (NightPhase + Game).
        // STOMP broadcasts are deferred to afterCommit so the frontend's getGameState
        // sees committed data (game.phase=NIGHT, nightPhase record exists).
        initNightInternal(gameId, newDayNumber, previousGuardTarget, withWaiting)

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() {
                    broadcastNightInit(gameId, newDayNumber, withWaiting)
                    launchRoleLoop(gameId, newDayNumber, withWaiting)
                }
            })
        } else {
            // No transaction (e.g., tests or already in a coroutine context)
            broadcastNightInit(gameId, newDayNumber, withWaiting)
            launchRoleLoop(gameId, newDayNumber, withWaiting)
        }
    }

    /**
     * Signal that the current night action for [gameId] is complete.
     * Unblocks the awaiting coroutine so it advances to the next sub-phase.
     * Safe to call multiple times — extra calls are no-ops.
     *
     * CRITICAL: the actual release of the coroutine is deferred to the caller's
     * `afterCommit` hook. Callers (e.g. GameActionDispatcher.SEER_CHECK handler)
     * run inside an @Transactional that writes role-specific state like
     * seerCheckedUserId / witchPoisonTargetUserId. The role-loop coroutine runs
     * on a separate thread and, as soon as it wakes, re-reads NightPhase from a
     * new transaction and calls save() with the whole entity — a JPA MERGE.
     *
     * If the coroutine wakes before the caller's tx has committed, its read
     * returns the pre-commit state (role-action fields null), and its save
     * writes that back — wiping the field just written by the caller. Surface
     * symptom: SEER_CHECK completes, sub-phase advances to SEER_RESULT, but
     * seerCheckedUserId is silently null on the next getGameState call, so the
     * frontend can't render the result UI and the game hangs. Deferring the
     * completion to afterCommit guarantees the coroutine's next read sees the
     * just-committed state.
     */
    fun submitAction(gameId: Int) {
        val thread = Thread.currentThread().name
        val txActive = TransactionSynchronizationManager.isActualTransactionActive()
        // [race] Two critical facts for diagnosing the NightPhase-field-wipe race:
        //   1. Which thread called submitAction — almost always the HTTP worker
        //      (e.g. `nio-8080-exec-*`). Compare with the coroutine thread
        //      (`*-dispatcher-worker-*`) on the matching `[race] read` log below.
        //   2. Whether the caller is inside an @Transactional. If yes, we MUST
        //      defer to afterCommit; releasing now would wake the coroutine
        //      before the handler's write (seerCheckedUserId, wolfTargetUserId,
        //      witchPoisonTargetUserId, guardTargetUserId) is visible to other
        //      sessions, and the coroutine's subsequent merge/save can stomp it.
        if (txActive) {
            log.info("[race] submitAction game=$gameId thread=$thread txActive=true → deferring release to afterCommit")
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() {
                    log.info("[race] afterCommit fired game=$gameId thread=${Thread.currentThread().name} → releasing coroutine (HTTP tx fully committed; field writes are now visible)")
                    releaseActionSignal(gameId)
                }

                override fun afterCompletion(status: Int) {
                    // Log rollback / mixed completion so we can tell a hang apart from a
                    // silent tx failure (e.g. constraint violation inside the handler).
                    if (status != STATUS_COMMITTED) {
                        log.warn("[race] afterCompletion game=$gameId status=$status (NOT committed) — coroutine will NOT be released from this submitAction call; game may hang unless another action is retried")
                    }
                }
            })
        } else {
            // No active transaction (tests, coroutine-internal callers, bot scripts).
            // Safe to release immediately because there's no pending write to wait for.
            log.info("[race] submitAction game=$gameId thread=$thread txActive=false → releasing immediately (no write-visibility barrier needed)")
            releaseActionSignal(gameId)
        }
    }

    private fun releaseActionSignal(gameId: Int) {
        // Queue the signal first, then look for the deferred. The role loop installs its
        // deferred and then takes the queued signal, so whichever side runs second sees the
        // other's write. Looking first lost the signal when the loop installed its deferred
        // and found no signal between that look and the queueing: the night hung.
        queuedActionSignals[gameId] = true
        val deferred = pendingActions[gameId]
        if (deferred == null) {
            // The role loop has not yet reached its deferred.await (the action arrived between
            // the subphase DB-write and deferred creation, or during the initial audio-warmup
            // delay). The next deferred-await for this game consumes the queued signal.
            log.info("[submitAction] No pending action for game $gameId — queuing signal for next await")
        } else if (queuedActionSignals.remove(gameId) == true) {
            log.info("[submitAction] Completing pending action for game $gameId")
            deferred.complete(Unit)
        }
        // else: the loop took the signal itself and completed the deferred.
    }

    /**
     * End-of-night handler. Computes pending kills (wolf target unless saved
     * by witch antidote or guard, plus witch poison) but does NOT apply them
     * to `player.alive` yet — kills are deferred until the host clicks
     * REVEAL_NIGHT_RESULT (via [GamePhasePipeline.revealNightResult] →
     * [applyNightKills]).
     *
     * Why deferred: traditional 狼人杀 with sheriff requires the Day 1 sheriff
     * election to run BEFORE the death announcement so N1 victims can still
     * 上警 / use 挡刀 tactics. Decoupling the kill computation from the kill
     * application lets the sheriff election see N1 victims as alive.
     *
     * Win check uses *projected* alive (current alive minus pending kills) so
     * a wolf-parity-on-N1 short-circuit ends the game without spinning up a
     * sheriff election that would never matter (Q1=a).
     */
    @Transactional
    fun resolveNightKills(context: GameContext, nightPhase: NightPhase) {
        val gameId = context.gameId
        if (nightPhase.subPhase == NightSubPhase.COMPLETE) {
            log.warn("[resolveNightKills] Night phase already COMPLETE for game $gameId, skipping double-resolution")
            return
        }

        val immunity = perkService.night1Immunity(gameId)
        val pendingKills = computePendingKills(nightPhase, immunity, context.players)
        val charmVictim = RoleRules.charmVictimAtNight(nightPhase, context.players, pendingKills)

        // Record which night-1 immunity perks actually took effect. Status stays
        // ACTIVE (still immune for re-computations); CONSUMED or RETURNED is decided
        // once at game end by PerkSettlementService.
        if (nightPhase.dayNumber == 1) {
            val saved = night1PerkDecisiveSaves(nightPhase, immunity, context.players)
            if (saved.isNotEmpty()) {
                perkService.markNight1Triggered(gameId, saved)
            }
        }

        nightPhase.subPhase = NightSubPhase.COMPLETE
        nightPhaseRepository.save(nightPhase)

        // Win check on PROJECTED alive (current alive minus pending kills).
        // Important: we have NOT flipped player.alive yet, so we filter manually.
        val projectedAlive = context.alivePlayers.filterNot { it.userId in pendingKills }
        val counterplay = buildCounterplay(context)
        fun checkWin(alive: List<GamePlayer>) = winConditionChecker.check(
            alivePlayers = alive,
            mode = context.room.winCondition,
            trigger = WinCheckTrigger.POST_NIGHT,
            counterplay = counterplay,
            roster = context.players,
        )
        // W15: the 殉情 resolves first. With the 狼美人 still counted, POST_NIGHT can only find a wiped
        // side (no HARD_MODE shortcut, Q12); a winner there is final, else the normal check.
        val beauty = charmVictim?.let { context.players.first { it.role == PlayerRole.WOLF_BEAUTY } }
        val winner = beauty?.let { checkWin(projectedAlive + it) } ?: checkWin(projectedAlive)

        if (winner != null) {
            // Game over: apply kills now (deaths are real, no further sheriff
            // election or reveal needed) and broadcast.
            applyNightKills(gameId, pendingKills)
            actionLogService.recordNightDeaths(gameId, nightPhase.dayNumber, pendingKills)
            if (beauty != null && charmVictim != null) {
                actionLogService.recordCharmDeath(gameId, nightPhase.dayNumber, beauty.userId, charmVictim)
            }
            context.game.apply {
                this.winner = winner
                phase = GamePhase.GAME_OVER
                endedAt = LocalDateTime.now()
            }
            gameRepository.save(context.game)
            rewardSettlementService.settle(gameId, winner)

            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                    override fun afterCommit() {
                        try {
                            stompPublisher.broadcastGame(gameId, DomainEvent.NightResult(gameId, bySeat(pendingKills, context.players)))
                        } catch (e: Exception) {
                            log.error("[resolveNightKills] Failed to broadcast NightResult for game $gameId", e)
                        }
                        try {
                            stompPublisher.broadcastGame(gameId, DomainEvent.GameOver(gameId, winner))
                        } catch (e: Exception) {
                            log.error("[resolveNightKills] Failed to broadcast GameOver for game $gameId", e)
                        }
                    }
                    override fun afterCompletion(status: Int) {
                        if (status != STATUS_COMMITTED) {
                            log.error("[resolveNightKills] Transaction not committed for game $gameId, status: $status")
                        }
                    }
                })
            } else {
                stompPublisher.broadcastGame(gameId, DomainEvent.NightResult(gameId, bySeat(pendingKills, context.players)))
                stompPublisher.broadcastGame(gameId, DomainEvent.GameOver(gameId, winner))
            }
        } else if (
            context.game.dayNumber == 1 &&
            context.room.hasSheriff &&
            context.game.sheriffUserId == null &&
            sheriffElectionRepository.findByGameId(gameId).isEmpty
        ) {
            // Day 1 + sheriff enabled + no sheriff yet: jump straight into
            // SHERIFF_ELECTION. Kills remain deferred — N1 victims are still
            // alive in DB and can sign up / speak / vote during the election.
            context.game.phase = GamePhase.SHERIFF_ELECTION
            context.game.subPhase = null
            gameRepository.save(context.game)
            sheriffElectionRepository.save(SheriffElection(gameId = gameId))

            // Day 1 morning cue: rooster + day_time travel with the
            // NIGHT→SHERIFF_ELECTION transition (not the later
            // SHERIFF_ELECTION→DAY_DISCUSSION). Without this cue the
            // campaign starts in silence after GUARD's close-eyes, leaving
            // players unsure when to open their eyes.
            val audioSequence = audioService.calculatePhaseTransition(
                gameId = gameId,
                oldPhase = GamePhase.NIGHT,
                newPhase = GamePhase.SHERIFF_ELECTION,
                oldSubPhase = null,
                newSubPhase = ElectionSubPhase.SIGNUP.name,
                room = context.room,
            )

            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                    override fun afterCommit() {
                        try {
                            stompPublisher.broadcastGame(
                                gameId,
                                DomainEvent.PhaseChanged(gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SIGNUP.name),
                            )
                        } catch (e: Exception) {
                            log.error("[resolveNightKills] Failed to broadcast SHERIFF_ELECTION/SIGNUP transition for game $gameId", e)
                        }
                        // Schedule the morning cue with a brief silence pause so players
                        // perceive: guard_close_eyes ends → silence → rooster + day_time.
                        // Server-side delay is the simplest way to space the two
                        // STOMP frames apart and let the frontend audio queue drain.
                        coroutineScope.launch {
                            delay(sheriffMorningCueDelayMs.milliseconds)
                            try {
                                stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
                            } catch (e: Exception) {
                                log.error("[resolveNightKills] Failed to broadcast AudioSequence for game $gameId (non-critical)", e)
                            }
                        }
                    }
                })
            } else {
                stompPublisher.broadcastGame(
                    gameId,
                    DomainEvent.PhaseChanged(gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SIGNUP.name),
                )
                coroutineScope.launch {
                    delay(sheriffMorningCueDelayMs.milliseconds)
                    stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
                }
            }
        } else {
            // No game-over, no sheriff election to open: transition to
            // DAY_DISCUSSION/RESULT_HIDDEN. Kills remain deferred. The
            // NightResult event + onDayEnter hooks are broadcast at host
            // REVEAL_NIGHT_RESULT — broadcasting them now would leak the
            // pending kill list to all browsers before the host has a chance
            // to control the reveal moment.
            val game = context.game
            game.phase = GamePhase.DAY_DISCUSSION
            game.subPhase = DaySubPhase.RESULT_HIDDEN.name
            gameRepository.save(game)

            val audioSequence = audioService.calculatePhaseTransition(
                gameId = gameId,
                oldPhase = GamePhase.NIGHT,
                newPhase = GamePhase.DAY_DISCUSSION,
                oldSubPhase = null,
                newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
                room = context.room,
            )

            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                    override fun afterCommit() {
                        try {
                            stompPublisher.broadcastGame(
                                gameId,
                                DomainEvent.PhaseChanged(gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name)
                            )
                        } catch (e: Exception) {
                            log.error("[resolveNightKills] CRITICAL: Failed to broadcast PhaseChanged for game $gameId", e)
                        }
                        try {
                            stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
                        } catch (e: Exception) {
                            log.error("[resolveNightKills] Failed to broadcast AudioSequence for game $gameId (non-critical)", e)
                        }
                        fireDayEnterHooks(gameId, context)
                    }
                    override fun afterCompletion(status: Int) {
                        if (status != STATUS_COMMITTED) {
                            log.error("[resolveNightKills] Transaction not committed for game $gameId, status: $status")
                        }
                    }
                })
            } else {
                stompPublisher.broadcastGame(
                    gameId,
                    DomainEvent.PhaseChanged(gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name)
                )
                stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
                fireDayEnterHooks(gameId, context)
            }
        }
    }

    /**
     * Broadcast onDayEnter events for handlers whose role is currently alive.
     * With Variant B's deferred kills, "alive" here means alive at end-of-night
     * BEFORE the host reveal applies pending kills — so a soon-to-be-dead
     * player's role handler still fires onDayEnter. Default handler impl is
     * empty, so this is mostly a no-op; custom impls that want to gate on
     * accurate alive state should re-check via context.alivePlayerById.
     */
    private fun fireDayEnterHooks(gameId: Int, context: GameContext) {
        try {
            val activeRoles = context.alivePlayers.map { it.role }.toSet()
            handlers.filter { it.role in activeRoles }.forEach { handler ->
                try {
                    val events = handler.onDayEnter(context)
                    events.forEach { stompPublisher.broadcastGame(gameId, it) }
                } catch (e: Exception) {
                    log.error("[resolveNightKills] Failed to execute onDayEnter for ${handler.role}, game $gameId", e)
                }
            }
        } catch (e: Exception) {
            log.error("[resolveNightKills] Failed to execute onDayEnter hooks for game $gameId (non-critical)", e)
        }
    }

    /**
     * Compute pending kills for [nightPhase], folding in any first-night
     * immunity perk holders for the game. Every production caller MUST use
     * this overload (not the pure one below) or the kill list will disagree
     * across call sites and leak the immune player's "death" in the UI.
     */
    fun computePendingKills(gameId: Int, nightPhase: NightPhase): List<String> =
        computeKills(nightPhase, perkService.night1Immunity(gameId), gamePlayerRepository.findByGameId(gameId))

    /**
     * Compute the set of pending kills from a NightPhase row. Pure function —
     * does not touch DB. Public so [GamePhasePipeline.revealNightResult] can
     * call it to figure out which players to flip alive=false on the reveal
     * click.
     *
     * Wolf target dies unless exactly one of witch antidote / guard saved it
     * (both = 同守同救, the target dies), or (night 1 only) the target holds the
     * first-night immunity perk — indistinguishable from a save: only the final kill
     * list is filtered, the witch still saw the attack. Witch poison target
     * dies unless (night 1 only) it holds poison immunity. The mechanical wolf's shield (`mechGuardTargetUserId`) is absolute:
     * it blocks the wolf kill and any poison on that player; the mechanical wolf's
     * own poison (`mechPoisonTargetUserId`) kills like the witch's. When the 狼美人 dies,
     * the player she charmed that night dies with her (殉情); nothing stops it.
     *
     * The result is sorted by user id, not by seat, so it does not reveal which death
     * came from which source; apply seat order at display time via [bySeat].
     */
    fun computePendingKills(nightPhase: NightPhase, immunity: Night1Immunity, players: List<GamePlayer>): List<String> =
        computeKills(nightPhase, immunity, players)

    /**
     * Apply pending night kills to game_players (flip alive=false). Idempotent
     * — already-dead targets are skipped. Called at host REVEAL_NIGHT_RESULT
     * (and during [resolveNightKills]'s game-over branch when the win check
     * fires immediately).
     */
    @Transactional
    fun applyNightKills(gameId: Int, killIds: List<String>) {
        // Night-of-day-N kills are applied while game.dayNumber is still N
        // (dayNumber only advances at the next night init).
        val diedDay = gameRepository.findById(gameId).map { it.dayNumber }.orElse(null)
        for (killId in killIds.distinct()) {
            gamePlayerRepository.findByGameIdAndUserId(gameId, killId).ifPresent { player ->
                if (player.alive) {
                    player.alive = false
                    player.diedDay = diedDay
                    gamePlayerRepository.save(player)
                }
            }
        }
    }

    /**
     * Launch the night phase coroutine. Replaces any previously running coroutine for this game.
     * Calls [initNightInternal] + [broadcastNightInit] first, then runs the role loop.
     * Used by tests — production callers should use [initNight].
     */
    fun startNightPhase(gameId: Int, newDayNumber: Int, previousGuardTarget: String? = null, withWaiting: Boolean = false): Job {
        activeNightJobs[gameId]?.cancel()

        val job = coroutineScope.launch {
            try {
                initNightInternal(gameId, newDayNumber, previousGuardTarget, withWaiting)
                broadcastNightInit(gameId, newDayNumber, withWaiting)
                runNightWithRecovery(gameId, newDayNumber, withWaiting, resume = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("[startNightPhase] Night init failed for game $gameId", e)
            } finally {
                activeNightJobs.remove(gameId, coroutineContext.job)
            }
        }

        activeNightJobs[gameId] = job
        log.info("[startNightPhase] Started night phase for game $gameId, day=$newDayNumber")
        return job
    }

    /**
     * Cancel the running night coroutine for [gameId].
     */
    fun cancelNightPhase(gameId: Int) {
        log.info("[cancelNightPhase] Cancelling night phase for game $gameId")
        activeNightJobs[gameId]?.cancel()
        activeNightJobs.remove(gameId)
        pendingActions.remove(gameId)
        queuedActionSignals.remove(gameId)
        (handlers.firstOrNull { it.role == PlayerRole.WEREWOLF } as? WerewolfHandler)?.resetKillLock(gameId)
        nightTurnLedger.clear(gameId)
        sentNightAudio.removeIf { it.first == gameId }
        stalledNights.remove(gameId)
    }

    /** True when the night loop of [gameId] gave up and waits for the host (the night state shows it). */
    fun isStalled(gameId: Int): Boolean = gameId in stalledNights

    /**
     * HOST_RESUME_NIGHT: restart a night loop that stopped. It continues from the saved
     * sub-phase (see [nightRoleLoop]); turns already taken and cues already played are not repeated.
     */
    fun resumeNight(request: GameActionRequest, context: GameContext): GameActionResult {
        val game = context.game
        val gameId = context.gameId
        if (request.actorUserId != game.hostUserId) return GameActionResult.Rejected("Only the host can resume the night")
        if (game.phase != GamePhase.NIGHT) return GameActionResult.Rejected("The game is not in the night phase")
        // Never two loops for one game.
        if (activeNightJobs[gameId]?.isActive == true) return GameActionResult.Rejected("The night is already running")

        stalledNights.remove(gameId)
        log.warn("[night-loop] game={} day={} host restarts the night loop", gameId, game.dayNumber)
        val restart = {
            launchRoleLoop(gameId, game.dayNumber, withWaiting = false, resume = true)
            stompPublisher.broadcastGame(gameId, DomainEvent.NightLoopStatus(gameId, stalled = false))
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() = restart()
            })
        } else restart()
        return GameActionResult.Success()
    }

    /** Every game that still has night state in memory; [cancelNightPhase] clears one. */
    fun trackedGameIds(): Set<Int> =
        activeNightJobs.keys + pendingActions.keys + queuedActionSignals.keys + nightTurnLedger.gameIds() +
            sentNightAudio.mapTo(mutableSetOf()) { it.first } + stalledNights +
            ((handlers.firstOrNull { it.role == PlayerRole.WEREWOLF } as? WerewolfHandler)?.lockedGameIds() ?: emptySet())

    // ── Internal helpers ────────────────────────────────────────────────────

    /**
     * Launch only the role loop (DB init already done by [initNight]).
     */
    private fun launchRoleLoop(gameId: Int, dayNumber: Int, withWaiting: Boolean, resume: Boolean = false) {
        activeNightJobs[gameId]?.cancel()
        val job = coroutineScope.launch {
            try {
                // Wait for night init audio (goes_dark_close_eyes + wolf_howl) to finish
                // before role audio starts. Without this, the first role's open-eyes AudioSequence
                // (gargoyle_open_eyes or wolf_open_eyes) arrives immediately and overrides the init
                // AudioSequence on the frontend. A restart plays no init audio.
                if (!resume) delay(nightInitAudioDelayMs.milliseconds)
                runNightWithRecovery(gameId, dayNumber, withWaiting, resume)
            } finally {
                // Only this job's own entry: a newer loop may already be registered.
                activeNightJobs.remove(gameId, coroutineContext.job)
            }
        }
        activeNightJobs[gameId] = job
        log.info("[launchRoleLoop] Launched role loop for game $gameId, day=$dayNumber")
    }

    /**
     * Core coroutine: iterates active roles sequentially.
     *
     * For each role:
     *   1. Broadcast open_eyes audio
     *   2. Delay [RoleDelayConfig.audioWarmupMs]
     *   3. If alive:  for each sub-phase → update DB + NightSubPhaseChanged + await action (with timeout)
     *      If dead:   set first sub-phase in DB + NightSubPhaseChanged + delay [RoleDelayConfig.deadRoleDelayMs]
     *   4. Broadcast close_eyes audio
     *   5. Delay [RoleDelayConfig.audioCooldownMs]
     *   6. If not last role: delay [RoleDelayConfig.interRoleGapMs]
     *
     * Then calls [resolveNightKills] → DAY.
     */
    private suspend fun runNightWithRecovery(gameId: Int, dayNumber: Int, withWaiting: Boolean, resume: Boolean) {
        var resuming = resume
        for (attempt in 1..loopMaxAttempts) {
            try {
                nightRoleLoop(gameId, dayNumber, withWaiting, resuming)
                if (attempt > 1) log.warn("[night-loop] game={} day={} recovered on attempt {}/{}", gameId, dayNumber, attempt, loopMaxAttempts)
                sentNightAudio.removeIf { it.first == gameId } // night resolved: no restart can need it
                return
            } catch (e: CancellationException) {
                throw e // a cancelled night (game cancelled, next night started) is not a failure
            } catch (e: Exception) {
                log.error("[night-loop] game=$gameId day=$dayNumber attempt $attempt/$loopMaxAttempts failed", e)
                if (attempt < loopMaxAttempts) delay(loopRetryDelayMs.milliseconds)
                resuming = true
            }
        }
        stalledNights.add(gameId)
        log.error("[night-loop] game={} day={} STALLED after {} attempts; waiting for the host (HOST_RESUME_NIGHT)", gameId, dayNumber, loopMaxAttempts)
        try {
            stompPublisher.broadcastGame(gameId, DomainEvent.NightLoopStatus(gameId, stalled = true))
        } catch (e: Exception) {
            log.error("[night-loop] game=$gameId: failed to broadcast the stall (the host sees it on the next state fetch)", e)
        }
    }

    /**
     * Where a restarted loop picks up in [steps]: after the saved sub-phase if its turn was
     * already taken ([NightTurnLedger]), otherwise at it.
     * shortcut: a turn claimed by a request that later rolls back counts as taken; the window is
     * milliseconds and needs a loop failure at the same moment. Upgrade if it is ever seen.
     */
    private fun resumeIndex(gameId: Int, dayNumber: Int, saved: NightSubPhase, steps: List<NightSubPhase>): Int {
        val i = steps.indexOf(saved)
        if (i < 0) return 0 // WAITING: nothing has run yet
        if (!nightTurnLedger.isClaimed(gameId, dayNumber, saved)) return i
        // The queued signal belongs to this finished turn; left in place it would end the next turn at once.
        queuedActionSignals.remove(gameId)
        return i + 1
    }

    private suspend fun nightRoleLoop(gameId: Int, dayNumber: Int, withWaiting: Boolean, resume: Boolean = false) {
        // A restart reads where the failed run stopped; a night already resolved is done.
        val saved = if (resume) {
            nightPhaseRepository.findByGameIdAndDayNumber(gameId, dayNumber)
                .orElseThrow { IllegalStateException("[nightRoleLoop] NightPhase not found for game $gameId, day $dayNumber") }
                .subPhase
        } else null
        if (saved == NightSubPhase.COMPLETE) return
        if (saved != null) log.warn("[night-loop] game={} day={} restarting from saved sub-phase {}", gameId, dayNumber, saved)

        // When the game starts in WAITING (sheriff-election night), pause before wolves open eyes.
        val waitFirst = if (saved != null) saved == NightSubPhase.WAITING else withWaiting
        if (waitFirst) {
            log.info("[nightRoleLoop] game=$gameId: waiting ${waitingDelayMs}ms before night sequence starts")
            delay(waitingDelayMs.milliseconds)
        }

        val context = contextLoader.load(gameId)
        val gameConfig = context.room.config
            ?: throw IllegalArgumentException("[nightRoleLoop] Room.config is null for game $gameId — set GameConfig before starting night")

        val activeRoles = activeNightRoles(context.room, dayNumber)

        val activeHandlers = handlers.filter { it.role in activeRoles }
        log.info("[nightRoleLoop] game=$gameId: roles=${activeHandlers.map { it.role }}")

        // Global index of the first sub-phase still to run (0 on a normal start).
        val start = saved?.let { resumeIndex(gameId, dayNumber, it, activeHandlers.flatMap { h -> h.nightSubPhases() }) } ?: 0
        var step = 0

        for ((index, handler) in activeHandlers.withIndex()) {
            val role = handler.role
            val config = gameConfig.getDelayForRole(role)
            val firstStep = step
            val subPhases = handler.nightSubPhases()
            step += subPhases.size
            val isLastRole = index == activeHandlers.lastIndex

            if (subPhases.isNotEmpty() && step <= start) {
                // Finished before a restart: only a close-eyes cue that never went out is still owed.
                if (RoleRegistry.getCloseEyesAudio(role)?.let { broadcastAudio(gameId, dayNumber, it) } == true) {
                    delay(config.audioCooldownMs.milliseconds)
                    if (!isLastRole) delay(config.interRoleGapMs.milliseconds)
                }
                continue
            }
            // Only the living pack acts in the WEREWOLF turn. A lone wolf (mechanical wolf, gargoyle) kills
            // in its own turn, so with only it left this turn runs out like a dead role's.
            val isAlive = RoleRules.nightTurnActors(role, context.alivePlayers).isNotEmpty()

            log.info("[nightRoleLoop] game=$gameId: role=$role alive=$isAlive")

            // 1. Open eyes — each role owns its own audio (decoupled from phase-transition
            // audio). The NIGHT_INIT_AUDIO_DELAY_MS delay above ensures the night-entry
            // sequence (goes_dark_close_eyes + wolf_howl) has finished playing client-side
            // before this role's open-eyes sequence arrives and the frontend queue resets.
            // Skipped (with its warm-up) when a restart finds this role's eyes already open.
            if (RoleRegistry.getOpenEyesAudio(role)?.let { broadcastAudio(gameId, dayNumber, it) } != false) {
                delay(config.audioWarmupMs.milliseconds)
            }

            if (isAlive) {
                // Alive role: iterate each sub-phase, await player action for each.
                // NO timeout — wait indefinitely until submitAction(gameId) is called.
                // IMPORTANT: Reload nightPhase from DB before each save. Action handlers
                // (e.g. SeerHandler) modify the same DB record via a different JPA entity.
                // Reusing a stale entity would overwrite their changes (e.g. seerCheckedUserId).
                for ((k, subPhase) in subPhases.withIndex()) {
                    if (firstStep + k < start) continue // finished before a restart
                    // [race] READ — if the race is live, this read happens before the
                    // handler's HTTP tx commits and the role-action fields read as null.
                    // On the fixed path (submitAction defers to afterCommit), the read
                    // always happens AFTER commit so the fields are visible here.
                    val nightPhase = nightPhaseRepository.findByGameIdAndDayNumber(gameId, dayNumber)
                        .orElseThrow { IllegalStateException("[nightRoleLoop] NightPhase not found for game $gameId, day $dayNumber") }
                    logNightPhaseFields("read-before-save", gameId, dayNumber, subPhase, nightPhase)

                    nightPhase.subPhase = subPhase
                    // [race] SAVE — if the read above returned null for a role-action
                    // field that should be populated, the subsequent merge stomps the
                    // DB row back to null. The "save-about-to-merge" log pairs with the
                    // preceding "read-before-save" to prove stomp vs preserve.
                    logNightPhaseFields("save-about-to-merge", gameId, dayNumber, subPhase, nightPhase)
                    nightPhaseRepository.updateSubPhase(gameId, dayNumber, subPhase)
                    stompPublisher.broadcastGame(gameId, DomainEvent.NightSubPhaseChanged(gameId, subPhase))

                    val deferred = CompletableDeferred<Unit>()
                    pendingActions[gameId] = deferred
                    // Honor any signal that arrived while the coroutine was still
                    // setting up — without this, an action submitted between
                    // nightPhaseRepository.save and pendingActions.put would hang.
                    if (queuedActionSignals.remove(gameId) == true) {
                        deferred.complete(Unit)
                    }
                    deferred.await()
                    pendingActions.remove(gameId)

                    log.info("[nightRoleLoop] game=$gameId: sub-phase $subPhase completed")
                }
            } else {
                // Dead role: walk the same sub-phases a live holder shows (e.g. the seer's
                // SEER_RESULT) so the night does not reveal who is dead. Same total delay.
                val perSubPhaseMs = config.deadRoleDelayMs / subPhases.size.coerceAtLeast(1)
                if (subPhases.isEmpty()) delay(config.deadRoleDelayMs.milliseconds)
                for ((k, subPhase) in subPhases.withIndex()) {
                    if (firstStep + k < start) continue // finished before a restart
                    val nightPhase = nightPhaseRepository.findByGameIdAndDayNumber(gameId, dayNumber)
                        .orElseThrow { IllegalStateException("[nightRoleLoop] NightPhase not found for game $gameId, day $dayNumber") }
                    logNightPhaseFields("read-dead-role", gameId, dayNumber, subPhase, nightPhase)
                    nightPhase.subPhase = subPhase
                    logNightPhaseFields("save-dead-role", gameId, dayNumber, subPhase, nightPhase)
                    nightPhaseRepository.updateSubPhase(gameId, dayNumber, subPhase)
                    stompPublisher.broadcastGame(gameId, DomainEvent.NightSubPhaseChanged(gameId, subPhase))
                    delay(perSubPhaseMs.milliseconds)
                }
            }

            // 3. Close eyes
            RoleRegistry.getCloseEyesAudio(role)?.let { broadcastAudio(gameId, dayNumber, it) }
            delay(config.audioCooldownMs.milliseconds)

            // 4. Inter-role gap (not after the last role)
            if (!isLastRole) {
                delay(config.interRoleGapMs.milliseconds)
            }
        }

        val resolve = {
            // Reload fresh context + night phase to pick up all actions committed during the night
            val freshContext = contextLoader.load(gameId)
            val freshNightPhase = nightPhaseRepository.findByGameIdAndDayNumber(gameId, dayNumber)
                .orElseThrow { IllegalStateException("[nightRoleLoop] NightPhase not found at end of night for game $gameId") }

            log.info("[nightRoleLoop] game=$gameId: resolving night kills (wolfTarget=${freshNightPhase.wolfTargetUserId})")
            resolveNightKills(freshContext, freshNightPhase)
        }
        // One transaction (a self-call skips @Transactional): GAME_OVER commits together with
        // its rewards, the day transition with its night-phase COMPLETE, and the broadcasts wait
        // for the commit. Without it, GAME_OVER was visible before settle() had run.
        if (transactionTemplate != null) transactionTemplate.executeWithoutResult { resolve() } else resolve()
    }

    /**
     * Initialise the NightPhase DB record and update Game to NIGHT.
     * Does NOT broadcast — call [broadcastNightInit] after the transaction commits.
     * Called synchronously by [initNight] and inside the coroutine by [startNightPhase].
     */
    private fun initNightInternal(gameId: Int, newDayNumber: Int, previousGuardTarget: String? = null, withWaiting: Boolean = false) {
        // Clear per-night locks so each new night starts fresh. A signal queued by a
        // late duplicate from the previous night must not complete this night's first turn.
        (handlers.firstOrNull { it.role == PlayerRole.WEREWOLF } as? WerewolfHandler)?.resetKillLock(gameId)
        queuedActionSignals.remove(gameId)
        nightTurnLedger.clear(gameId)
        sentNightAudio.removeIf { it.first == gameId }
        stalledNights.remove(gameId)

        val context = contextLoader.load(gameId)
        val initialSubPhase = if (withWaiting) NightSubPhase.WAITING else firstSubPhase(context, newDayNumber)

        val nightPhase = NightPhase(
            gameId = gameId,
            dayNumber = newDayNumber,
            subPhase = initialSubPhase,
            prevGuardTargetUserId = previousGuardTarget,
        )
        handlers.filter { it.role in activeNightRoles(context.room, newDayNumber) }.forEach { it.onNightInit(context, nightPhase) }
        nightPhaseRepository.save(nightPhase)

        val game = context.game
        game.phase = GamePhase.NIGHT
        game.subPhase = null
        game.dayNumber = newDayNumber
        game.daySkipVoting = false
        game.pendingShooterUserId = null // an unused day shot is lost
        game.selfDestructUserId = null
        game.selfDestructTakenUserId = null
        game.charmDeathUserId = null
        game.pkCandidateUserIds = null
        game.speechOrder = null
        game.speechIdx = null
        gameRepository.save(game)
    }

    /**
     * Broadcast PhaseChanged + AudioSequence for the night phase init.
     * Must be called AFTER the transaction that created the NightPhase has committed,
     * so the frontend's getGameState sees consistent DB state.
     */
    private fun broadcastNightInit(gameId: Int, nightNumber: Int, withWaiting: Boolean) {
        val context = contextLoader.load(gameId)
        val initialSubPhase = if (withWaiting) NightSubPhase.WAITING else firstSubPhase(context, nightNumber)

        val audioSequence = audioService.calculatePhaseTransition(
            gameId = gameId,
            oldPhase = GamePhase.DAY_DISCUSSION,
            newPhase = GamePhase.NIGHT,
            oldSubPhase = null,
            newSubPhase = initialSubPhase.name,
            room = context.room,
        )

        // Diagnostic: full visibility into the night-entry cue path. Pairs
        // with `[broadcastAudio]` log on role audio so the backend log
        // covers every audio frame published, not just the role-loop ones.
        log.info(
            "[broadcastNightInit] game=$gameId day=${context.game.dayNumber} " +
                    "withWaiting=$withWaiting initialSubPhase=${initialSubPhase.name} " +
                    "audioFiles=${audioSequence.audioFiles} priority=${audioSequence.priority}"
        )

        stompPublisher.broadcastGame(gameId, DomainEvent.PhaseChanged(gameId, GamePhase.NIGHT, initialSubPhase.name))
        stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
    }

    /**
     * Broadcast a single audio file as an AudioSequence event.
     */
    /**
     * [race] Dump every role-action field on a NightPhase at a critical point in the
     * role loop (immediately after a read, and immediately before the merge/save).
     *
     * How to read these logs to diagnose the wipe-on-merge race:
     *
     *   • `read-before-save`  → values the coroutine sees on the fresh fetch. If a
     *     field expected to be populated (because a handler just wrote it) shows
     *     `null`, the handler's tx had NOT yet committed when the coroutine fetched
     *     — the race is LIVE.
     *
     *   • `save-about-to-merge` → values on the detached entity the coroutine is
     *     about to hand to `save()` (JPA MERGE copies these fields onto the managed
     *     entity, overwriting committed state). Identical to the read-log unless
     *     the coroutine itself mutated a field in between.
     *
     * On the fixed path (submitAction defers to afterCommit), `read-before-save`
     * on the sub-phase that follows a handler write (e.g. SEER_RESULT right after
     * SEER_CHECK) MUST show the written field non-null. If it ever shows null, the
     * afterCommit hook isn't actually holding the coroutine back for this path.
     */
    private fun logNightPhaseFields(
        tag: String,
        gameId: Int,
        dayNumber: Int,
        subPhase: NightSubPhase,
        np: NightPhase,
    ) {
        log.info(
            "[race] {} game={} day={} subPhase={} thread={} -> wolfTarget={} seerChecked={} seerIsWolf={} witchAntidoteUsed={} witchPoisonTarget={} guardTarget={} mechLearn={} mechCheck={} mechPoison={} mechGuard={} mediumChecked={} mediumResultRole={} gargoyleChecked={} gargoyleResultRole={} wolfBeautyCharm={}",
            tag,
            gameId,
            dayNumber,
            subPhase,
            Thread.currentThread().name,
            np.wolfTargetUserId,
            np.seerCheckedUserId,
            np.seerResultIsWerewolf,
            np.witchAntidoteUsed,
            np.witchPoisonTargetUserId,
            np.guardTargetUserId,
            np.mechLearnTargetUserId,
            np.mechCheckTargetUserId,
            np.mechPoisonTargetUserId,
            np.mechGuardTargetUserId,
            np.mediumCheckedUserId,
            np.mediumResultRole,
            np.gargoyleCheckedUserId,
            np.gargoyleResultRole,
            np.wolfBeautyCharmUserId,
        )
    }

    /** Broadcasts a night cue once per night; returns false when it already went out (a restart). */
    private fun broadcastAudio(gameId: Int, dayNumber: Int, audioFile: String): Boolean {
        val key = Triple(gameId, dayNumber, audioFile)
        if (!sentNightAudio.add(key)) return false
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-$audioFile",
            phase = GamePhase.NIGHT,
            subPhase = "",
            audioFiles = listOf(audioFile),
            priority = 5,
            timestamp = System.currentTimeMillis(),
        )
        // Diagnostic: every audio publish leaves a trace so a missing-audio
        // regression can be classified as either "backend never broadcast"
        // (no line) vs "broadcast but transport/frontend lost it" (line present
        // + matching frontend [stomp] received line).
        log.info("[broadcastAudio] game=$gameId file=$audioFile id=${audioSequence.id}")
        try {
            stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, audioSequence))
        } catch (e: Exception) {
            sentNightAudio.remove(key) // not sent: a restart must still play it
            throw e
        }
        return true
    }

    private fun buildCounterplay(context: GameContext): HardModeCounterplay =
        HardModeCounterplay.of(context.alivePlayers, context.allNightPhases, knightDuelUsed = context.game.knightDuelTargetUserId != null)
}
