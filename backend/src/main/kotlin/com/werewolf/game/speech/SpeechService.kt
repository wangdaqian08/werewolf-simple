package com.werewolf.game.speech

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.timer.HostTimerService
import com.werewolf.game.timer.SpeechTimerExpired
import com.werewolf.model.ActionType
import com.werewolf.model.CandidateStatus
import com.werewolf.model.DaySubPhase
import com.werewolf.model.ElectionSubPhase
import com.werewolf.model.Game
import com.werewolf.model.GamePhase
import com.werewolf.model.GamePlayer
import com.werewolf.model.SheriffElection
import com.werewolf.model.VotingSubPhase
import com.werewolf.model.currentSpeechOrder
import com.werewolf.repository.GameRepository
import com.werewolf.repository.SheriffCandidateRepository
import com.werewolf.repository.SpeechTurnStore
import com.werewolf.service.ActionLogService
import com.werewolf.service.GameContextLoader
import com.werewolf.service.GameNotFoundException
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import com.werewolf.service.VoteInsightService
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service

/** Where speeches happen. Each stage keeps its order in a different place; the rules are the same. */
enum class SpeechStage { SHERIFF, DAY, PK }

/**
 * The speeches of one stage right now: who speaks in which order, whose turn it is
 * ([idx]; `idx == order.size` means all done) and who is [out] (quit or dead: skipped).
 */
data class Speech(val stage: SpeechStage, val order: List<String>, val idx: Int, val out: Set<String>) {
    val currentSpeakerId: String? get() = order.getOrNull(idx)
    val done: Boolean get() = idx >= order.size

    /** The first speaker at or after [from] who is not out, or `order.size` when nobody is left. */
    fun nextIdx(from: Int): Int = (from until order.size).firstOrNull { order[it] !in out } ?: order.size
}

/** The VIP-only countdown [seconds] a speaker who is not a VIP sees locked, and the [price] of 本局VIP. */
data class VipLock(val seconds: List<Long>, val price: Int)

/**
 * Speech rules shared by the sheriff campaign, the day discussion and the PK (tie-break)
 * speeches: who may start, pause, resume and end a speech, and what happens when one ends.
 *
 * - Nothing starts by itself: the current speaker or the host starts the countdown.
 * - The current speaker may pause and resume; only the host may force-end.
 * - At zero or on force-end the turn passes to the next speaker who is not out.
 * - Every command arrives through GameActionDispatcher and runs inside its transaction and
 *   game lock, so of two people acting at once the first wins and the second sees the new
 *   state and is rejected. Pause and resume are two commands, never a toggle.
 * - A countdown that runs out is not a command: it takes no lock and opens no transaction.
 *   It writes through [SpeechTurnStore], one conditional statement that changes nothing
 *   when a command was first.
 */
@Service
class SpeechService(
    private val gameRepository: GameRepository,
    private val sheriffCandidateRepository: SheriffCandidateRepository,
    private val hostTimerService: HostTimerService,
    private val sheriffService: SheriffService,
    private val stompPublisher: StompPublisher,
    private val contextLoader: GameContextLoader,
    private val actionLogService: ActionLogService,
    private val turnStore: SpeechTurnStore,
    private val voteInsightService: VoteInsightService,
) {
    private val log = LoggerFactory.getLogger(SpeechService::class.java)

    fun handle(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.playerById(request.actorUserId) == null)
            return GameActionResult.Rejected("Not a player in this game")
        if (request.actionType == ActionType.DAY_SET_SPEECH_ORDER) return setDayOrder(request, context)

        val speech = current(context)?.takeIf { !it.done }
            ?: return GameActionResult.Rejected("Nobody is speaking now")
        val isHost = request.actorUserId == context.game.hostUserId
        val isSpeaker = request.actorUserId == speech.currentSpeakerId
        return when (request.actionType) {
            ActionType.SPEECH_START -> {
                if (!isHost && !isSpeaker) return GameActionResult.Rejected("Only the speaker or the host can start the countdown")
                val seconds = (request.payload["durationSeconds"] as? Number)?.toLong()
                    ?: return GameActionResult.Rejected("durationSeconds required")
                // The length belongs to the speaker: the host's own VIP gives nobody else 3 minutes.
                val speakerId = speech.currentSpeakerId ?: return GameActionResult.Rejected("Nobody is speaking now")
                if (seconds in hostTimerService.vipPresetsSeconds && !voteInsightService.isVip(context.game, speakerId))
                    return GameActionResult.Rejected("Only a VIP speaker can have a ${seconds}s countdown")
                hostTimerService.start(context.gameId, seconds)
            }
            ActionType.SPEECH_PAUSE ->
                if (!isHost && !isSpeaker) GameActionResult.Rejected("Only the speaker or the host can pause the countdown")
                else hostTimerService.pause(context.gameId)
            ActionType.SPEECH_RESUME ->
                if (!isHost && !isSpeaker) GameActionResult.Rejected("Only the speaker or the host can resume the countdown")
                else hostTimerService.resume(context.gameId)
            ActionType.SPEECH_END -> {
                if (!isHost) return GameActionResult.Rejected("Only the host can end a speech")
                val timer = hostTimerService.snapshot(context.gameId)
                if (!timer.running && !timer.paused) return GameActionResult.Rejected("The speech has not started")
                advance(context, speech)
                GameActionResult.Success()
            }
            else -> GameActionResult.Rejected("Unknown speech action: ${request.actionType}")
        }
    }

    /**
     * The countdown ran out: the turn passes on. No lock and no transaction: the state is
     * read to work out the next speaker, and the write only happens if that run is still
     * the live one at that speaker (see [SpeechTurnStore]). A speaker who went out between
     * the read and the write is skipped by [settle] after the action that took them out.
     */
    @EventListener
    fun onTimerExpired(event: SpeechTimerExpired) {
        val context = try {
            contextLoader.load(event.gameId)
        } catch (e: GameNotFoundException) {
            return
        }
        val game = context.game
        val speech = current(context)?.takeIf { !it.done }
        val next = speech?.let { it.nextIdx(it.idx + 1) }
        val phaseAfter: Pair<GamePhase, String>? = when {
            speech == null || next == null -> {
                if (!turnStore.stopExpired(event.gameId, event.startedAt)) return
                null
            }
            speech.stage == SpeechStage.SHERIFF -> {
                val electionId = context.election?.id ?: return
                if (!turnStore.stopExpired(event.gameId, event.startedAt)) return
                val last = next == speech.order.size
                val newSub = if (last) ElectionSubPhase.VOTING else ElectionSubPhase.SPEECH
                val passed = turnStore.passSheriffTurn(
                    electionId, speech.idx, if (last) speech.idx else next, ElectionSubPhase.SPEECH.name, newSub.name,
                )
                if (passed) GamePhase.SHERIFF_ELECTION to newSub.name else null
            }
            else -> {
                val sub = game.subPhase ?: return
                // The last tied player has spoken: the re-vote opens by itself.
                val newSub = if (speech.stage == SpeechStage.PK && next == speech.order.size) VotingSubPhase.RE_VOTING.name else sub
                if (!turnStore.passTurnOnExpiry(event.gameId, event.startedAt, speech.idx, next, game.phase.name, sub, newSub)) return
                game.phase to newSub
            }
        }
        log.info("[SpeechService] expiry game=${event.gameId} stage=${speech?.stage} idx=${speech?.idx}->$next")
        stompPublisher.broadcastGame(event.gameId, DomainEvent.TimerUpdated(event.gameId, 0L, game.timerDurationMs, false))
        phaseAfter?.let { (phase, sub) -> stompPublisher.broadcastGame(event.gameId, DomainEvent.PhaseChanged(event.gameId, phase, sub)) }
    }

    /**
     * Run after every accepted action. Other actions change who is alive and which phase
     * the game is in; this puts the speeches back in step with that:
     * - no speech stage any more (自爆, a winning duel, a badge handover, the phase moved on)
     *   → a countdown still on the clock is cleared;
     * - the current speaker went out (declared out, lost a duel, shot) → the turn passes on.
     * The sheriff campaign handles its own quits in SheriffService.
     */
    fun settle(game: Game) {
        val gameId = game.gameId ?: return
        val timerActive = game.timerRunning || game.timerPausedRemainingMs != null
        val speechOpen = game.speechOrder != null && !game.daySpeechesDone()
        if (!timerActive && !speechOpen) return
        val context = contextLoader.load(gameId) // fresh: the action's own context predates its changes
        val speech = current(context)?.takeIf { !it.done }
        if (speech == null) {
            if (timerActive) hostTimerService.cancel(gameId)
        } else if (speech.stage != SpeechStage.SHERIFF && speech.currentSpeakerId in speech.out) {
            advance(context, speech)
        }
    }

    /** The speeches in progress in this game's current phase, or null when there are none. */
    fun current(context: GameContext): Speech? = when (stageOf(context)) {
        SpeechStage.SHERIFF -> context.election?.let { sheriffSpeech(it) }
        null -> null
        SpeechStage.DAY, SpeechStage.PK -> stageOf(context)?.let { stage ->
            val game = context.game
            val idx = game.speechIdx
            if (game.speechOrder == null || idx == null) null
            else Speech(stage, game.speechOrderIds(), idx, outOf(context.players))
        }
    }

    /**
     * The countdown lengths [userId] may start now. The VIP lengths are there only when the current
     * speaker is a VIP, and only for that speaker and the host: nobody else learns who paid. The lock
     * goes only to a speaker who is not a VIP, with the price; none when 本局VIP is not on sale.
     * Private game-state fields: timerPresetsSeconds and timerVipLock.
     */
    fun startLengths(context: GameContext?, userId: String): Map<String, Any?> {
        val all = hostTimerService.presetsSeconds
        val vipOnly = hostTimerService.vipPresetsSeconds
        val speakerId = speakerWhoMayStart(context, userId)
        // One VIP check per state read, and none for a caller who may not start the countdown.
        val vip = speakerId != null && context != null && voteInsightService.isVip(context.game, speakerId)
        val lock = if (!vip && speakerId == userId && vipOnly.isNotEmpty() && context != null)
            voteInsightService.price(context.game)?.let { VipLock(vipOnly, it) } else null
        return mapOf(
            "timerPresetsSeconds" to if (vip) all else all - vipOnly.toSet(),
            "timerVipLock" to lock,
        )
    }

    /** The current speaker, when [userId] may start their countdown (the speaker or the host); else null. */
    private fun speakerWhoMayStart(context: GameContext?, userId: String): String? {
        val speakerId = context?.let { current(it) }?.takeIf { !it.done }?.currentSpeakerId ?: return null
        return speakerId.takeIf { userId == it || userId == context.game.hostUserId }
    }

    /** Who must set the day order now, or null when no order is awaited. The host may always do it instead. */
    fun dayOrderChooser(context: GameContext): String? {
        if (stageOf(context) != SpeechStage.DAY || context.game.speechOrder != null) return null
        return aliveSheriff(context) ?: context.game.hostUserId
    }

    /** The public speech block of the game state, or null when no speech card is shown. */
    fun buildState(context: GameContext, displayName: (String) -> String): Map<String, Any?>? {
        val stage = stageOf(context) ?: return null
        val chooser = dayOrderChooser(context)
        val speech = current(context)
        if (speech == null && chooser == null) return null
        val timer = hostTimerService.snapshot(context.gameId)
        val status = when {
            speech == null -> "CHOOSING"
            speech.done -> "DONE"
            timer.running -> "RUNNING"
            timer.paused -> "PAUSED"
            else -> "WAITING"
        }
        val seatOf = context.players.associate { it.userId to it.seatIndex }
        val out = speech?.out ?: emptySet()
        return mapOf(
            "stage" to stage.name,
            "status" to status,
            "order" to (speech?.order ?: emptyList()).map {
                mapOf("userId" to it, "seatIndex" to (seatOf[it] ?: 0), "nickname" to displayName(it), "out" to (it in out))
            },
            "currentIdx" to (speech?.idx ?: 0),
            "currentSpeakerId" to speech?.takeIf { !it.done }?.currentSpeakerId,
            "chooserUserId" to chooser,
            // Public: every part of it follows from who is dead, who is alive and who holds the badge.
            "orderChoice" to chooser?.let {
                val choice = orderChoice(context)
                mapOf(
                    "kind" to choice.kind.name,
                    "lastNightDead" to choice.lastNightDead,
                    "options" to choice.options.map { o ->
                        mapOf(
                            "side" to o.side.name,
                            "anchorUserId" to o.anchorUserId,
                            "firstUserId" to o.order.firstOrNull(),
                            "seats" to o.order.map { seatOf[it] ?: 0 },
                        )
                    },
                )
            },
        )
    }

    // ── Private helpers ────────────────────────────────────────────────────────

    private fun stageOf(context: GameContext): SpeechStage? {
        val game = context.game
        return when {
            game.phase == GamePhase.SHERIFF_ELECTION && context.election?.subPhase == ElectionSubPhase.SPEECH ->
                SpeechStage.SHERIFF
            // 自爆 or a winning duel ends the day's speeches at once (daySkipVoting).
            game.phase == GamePhase.DAY_DISCUSSION && game.subPhase == DaySubPhase.RESULT_REVEALED.name &&
                !game.daySkipVoting -> SpeechStage.DAY
            game.phase == GamePhase.DAY_VOTING && game.subPhase == VotingSubPhase.PK_SPEECH.name -> SpeechStage.PK
            else -> null
        }
    }

    private fun sheriffSpeech(election: SheriffElection): Speech? {
        if (sheriffService.currentSpeakerId(election) == null) return null // order not drawn yet
        val order = election.currentSpeechOrder()
        val quit = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
            .filter { it.status == CandidateStatus.QUIT }.map { it.userId }.toSet()
        return Speech(SpeechStage.SHERIFF, order, election.currentSpeakerIdx, quit)
    }

    private fun outOf(players: List<GamePlayer>): Set<String> = players.filterNot { it.alive }.map { it.userId }.toSet()

    private fun aliveSheriff(context: GameContext): String? =
        context.game.sheriffUserId?.takeIf { context.alivePlayerById(it) != null }

    /** Ends the current speech and passes the turn on; after the last speaker the stage finishes. */
    private fun advance(context: GameContext, speech: Speech) {
        if (speech.stage == SpeechStage.SHERIFF) {
            sheriffService.advanceToNextSpeaker(context, context.election ?: error("No election in SPEECH"))
            return
        }
        hostTimerService.cancel(context.gameId)
        val game = context.game
        game.speechIdx = speech.nextIdx(speech.idx + 1)
        if (speech.stage == SpeechStage.PK && game.speechIdx == speech.order.size) {
            // The last tied player has spoken: the re-vote opens by itself.
            game.subPhase = VotingSubPhase.RE_VOTING.name
        }
        gameRepository.save(game)
        log.info("[SpeechService] advance game=${context.gameId} stage=${speech.stage} idx=${speech.idx}->${game.speechIdx}")
        stompPublisher.broadcastGameAfterCommit(
            context.gameId, DomainEvent.PhaseChanged(context.gameId, game.phase, game.subPhase ?: ""),
        )
    }

    /**
     * The orders that may be chosen now (see [dayOrderChoice]). Asked only while the order is awaited:
     * that is before the day's first speech, when the log's deaths of today are last night's dead.
     */
    private fun orderChoice(context: GameContext): DayOrderChoice = dayOrderChoice(
        context.players, aliveSheriff(context),
        actionLogService.nightAndShotDeaths(context.gameId, context.game.dayNumber),
    )

    /**
     * The badge holder — or the host, always — picks one of today's orders: the side (`payload.side`,
     * LEFT or RIGHT) and the player who speaks first under it (`targetUserId`). Anything that is not
     * on offer at this moment is refused, so a choice made on an old screen (a shot at dawn or a
     * player declared out came in between) sets nothing.
     */
    private fun setDayOrder(request: GameActionRequest, context: GameContext): GameActionResult {
        val chooser = dayOrderChooser(context)
            ?: return GameActionResult.Rejected("The speech order cannot be set now")
        if (request.actorUserId != chooser && request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only the sheriff or the host can set the speech order")
        val side = OrderSide.entries.firstOrNull { it.name == request.payload["side"] }
            ?: return GameActionResult.Rejected("side must be LEFT or RIGHT")
        val firstId = request.targetUserId ?: return GameActionResult.Rejected("targetUserId required")
        val order = orderChoice(context).options.firstOrNull { it.side == side && it.order.firstOrNull() == firstId }?.order
            ?: return GameActionResult.Rejected("That speech order is not on offer now")

        context.game.speechOrder = order.joinToString(",")
        context.game.speechIdx = 0
        gameRepository.save(context.game)
        val seatOf = context.players.associate { it.userId to it.seatIndex }
        actionLogService.recordSpeechOrder(context.gameId, context.game.dayNumber, order.map { seatOf[it] ?: 0 })
        stompPublisher.broadcastGameAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_REVEALED.name),
        )
        return GameActionResult.Success()
    }
}

/** True once the day speeches are all done — the host may then start the vote. */
fun Game.daySpeechesDone(): Boolean = speechOrder != null && (speechIdx ?: 0) >= speechOrderIds().size

/** The day / PK speech order as userIds (empty when not set). */
fun Game.speechOrderIds(): List<String> = speechOrder?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
