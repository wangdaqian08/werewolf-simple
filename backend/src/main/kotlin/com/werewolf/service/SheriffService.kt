package com.werewolf.service

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.timer.HostTimerService
import com.werewolf.model.*
import com.werewolf.repository.*
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Service
class SheriffService(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val sheriffElectionRepository: SheriffElectionRepository,
    private val sheriffCandidateRepository: SheriffCandidateRepository,
    private val voteRepository: VoteRepository,
    private val userRepository: UserRepository,
    private val stompPublisher: StompPublisher,
    private val actionLogService: ActionLogService,
    private val hostTimerService: HostTimerService,
) {
    val log = LoggerFactory.getLogger(SheriffService::class.java)
    // ── Action dispatcher ──────────────────────────────────────────────────────

    @Transactional
    fun handle(request: GameActionRequest, context: GameContext): GameActionResult {
        // Only players in this game take part in its election (an outsider's token could vote).
        if (context.playerById(request.actorUserId) == null)
            return GameActionResult.Rejected("Not a player in this game")
        return route(request, context)
    }

    private fun route(request: GameActionRequest, context: GameContext): GameActionResult = when (request.actionType) {
        ActionType.SHERIFF_CAMPAIGN -> signUp(request, context)
        ActionType.SHERIFF_QUIT -> quit(request, context)
        ActionType.SHERIFF_START_SPEECH -> startSpeech(request, context)
        ActionType.SHERIFF_REVEAL_RESULT -> revealResult(request, context)
        ActionType.SHERIFF_APPOINT -> appoint(request, context)
        ActionType.SHERIFF_PASS -> pass(request, context)
        ActionType.SHERIFF_CONFIRM_VOTE -> GameActionResult.Success() // vote already saved on SHERIFF_VOTE
        ActionType.SHERIFF_QUIT_CAMPAIGN -> quitCampaign(request, context)
        ActionType.SHERIFF_VOTE -> vote(request, context)
        ActionType.SHERIFF_ABSTAIN -> abstain(request, context)
        ActionType.SHERIFF_END_RESULT -> endResult(request, context)
        ActionType.SHERIFF_SET_SPEECH_ORDER -> setSpeechOrder(request, context)
        else -> GameActionResult.Rejected("Unknown sheriff action: ${request.actionType}")
    }

    // ── State builder (used by GameService.getGameState) ──────────────────────

    fun buildState(gameId: Int, game: Game, myPlayer: GamePlayer?, players: List<GamePlayer>): Map<String, Any?> {
        val election = sheriffElectionRepository.findByGameId(gameId).orElse(null) ?: return emptyMap()
        val electionId = election.id ?: return emptyMap()
        val candidates = sheriffCandidateRepository.findByElectionId(electionId)
        val userMap = userRepository.findAllById(candidates.map { it.userId }).associateBy { it.userId }
        val playerMap = players.associateBy { it.userId }

        val speakingOrderIds = election.speakingOrder?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val currentSpeakerId = election.currentSpeechOrder().getOrNull(election.currentSpeakerIdx)

        val myVoteRecord = myPlayer?.let {
            voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
                gameId, VoteContext.SHERIFF_ELECTION, game.dayNumber, it.userId
            ).orElse(null)
        }
        val myCandidate = candidates.firstOrNull { it.userId == myPlayer?.userId }

        val result = if (election.subPhase == ElectionSubPhase.RESULT || election.subPhase == ElectionSubPhase.TIED) {
            buildResult(gameId, game, candidates.filter { inRound(election, it.userId) }, userMap, playerMap)
        } else null

        // allVoted: every eligible player (alive, not a SPEECH-quitter) has cast a vote
        // Speech-quitters forfeited their vote and are excluded from eligibleVoterCount.
        val alivePlayerIds = players.filter { it.alive }.map { it.userId }.toSet()
        val ineligibleIds = candidates.filter { c ->
            c.status == CandidateStatus.RUNNING ||
                    (c.status == CandidateStatus.QUIT && speakingOrderIds.contains(c.userId))
        }.map { it.userId }.toSet().intersect(alivePlayerIds)
        val totalAlivePlayers = alivePlayerIds.size
        val eligibleVoterCount = totalAlivePlayers - ineligibleIds.size
        val submittedVotes = voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, game.dayNumber
        )
        val submittedVoteCount = submittedVotes.size
        val autoCountedVoters = ineligibleIds.size
        // allVoted is true when all eligible voters have submitted a vote (including voluntary abstains).
        // If eligibleVoterCount == 0 (all alive players are ineligible), voting is trivially complete.
        val allVoted = eligibleVoterCount == 0 || submittedVoteCount >= eligibleVoterCount

        // During SIGNUP, hide WHO joined the campaign — players must decide
        // without that information influencing their pick. The state still
        // exposes the requesting player's own candidacy row so the UI can show
        // Withdraw / Run-for-Sheriff correctly; everybody else sees only the
        // candidateCount + decisionProgress aggregates below.
        val candidatesOut: List<Map<String, Any?>> = if (election.subPhase == ElectionSubPhase.SIGNUP) {
            candidates.filter { it.userId == myPlayer?.userId }.map { c ->
                val user = userMap[c.userId]
                mapOf(
                    "userId" to c.userId,
                    "nickname" to (user?.nickname ?: c.userId),
                    "avatar" to user?.avatarUrl,
                    "status" to c.status.name,
                )
            }
        } else {
            candidates.map { c ->
                val user = userMap[c.userId]
                mapOf(
                    "userId" to c.userId,
                    "nickname" to (user?.nickname ?: c.userId),
                    "avatar" to user?.avatarUrl,
                    "status" to c.status.name,
                )
            }
        }

        val decisionProgress: Map<String, Int>? = if (election.subPhase == ElectionSubPhase.SIGNUP) {
            val aliveUserIds = players.filter { it.alive }.map { it.userId }.toSet()
            val decidedCount = candidates.count { it.userId in aliveUserIds }
            mapOf("decided" to decidedCount, "total" to aliveUserIds.size)
        } else null

        return mapOf(
            "subPhase" to election.subPhase.name,
            "timeRemaining" to 0,
            "candidates" to candidatesOut,
            "decisionProgress" to decisionProgress,
            "speakingOrder" to speakingOrderIds,
            "currentSpeakerId" to currentSpeakerId,
            // Round 2 (after a tie): the only candidates who can still be voted for. Null in round 1.
            "pkCandidates" to election.pkCandidateUserIds?.let { election.pkCandidates() },
            // hasPassed: player explicitly chose not to run (QUIT but was never in the speaking order)
            "hasPassed" to (myCandidate?.status == CandidateStatus.QUIT && !speakingOrderIds.contains(myPlayer?.userId)),
            "myVote" to myVoteRecord?.targetUserId,
            "abstained" to (myVoteRecord != null && myVoteRecord.targetUserId == null),
            // canVote: the dead (declared out mid-election), RUNNING candidates and speech-quitters
            // (QUIT in speaking order) cannot vote — the same checks vote() and abstain() reject on
            "canVote" to (myPlayer?.alive == true && !(
                    myCandidate?.status == CandidateStatus.RUNNING ||
                            (myCandidate?.status == CandidateStatus.QUIT && speakingOrderIds.contains(myPlayer.userId))
                    )),
            "allVoted" to allVoted,
            // voteProgress: ineligible voters (RUNNING candidates + speech-quitters) count as auto-voted
            "voteProgress" to mapOf("voted" to submittedVoteCount + autoCountedVoters, "total" to totalAlivePlayers),
            "result" to result,
            // Public while the vote is open: who has voted or abstained (ids only, never a target),
            // and who may vote in this round (the same players allVoted waits for).
            "votedPlayerIds" to submittedVotes.map { it.voterUserId }.takeIf { election.subPhase == ElectionSubPhase.VOTING },
            "voterIds" to (alivePlayerIds - ineligibleIds).toList().takeIf { election.subPhase == ElectionSubPhase.VOTING },
        )
    }

    // ── Private actions ────────────────────────────────────────────────────────

    private fun signUp(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.SIGNUP)
            return GameActionResult.Rejected("Sign-up period is over")

        val player = context.playerById(request.actorUserId)
            ?: return GameActionResult.Rejected("Player not found")
        if (!player.alive) return GameActionResult.Rejected("Dead players cannot run for sheriff")

        val electionId = election.id ?: error("Election has no ID")
        val priorCandidates = sheriffCandidateRepository.findByElectionId(electionId)
        val existing = priorCandidates.firstOrNull { it.userId == request.actorUserId }
        val updatedCandidates: List<SheriffCandidate> = if (existing != null) {
            existing.status = CandidateStatus.RUNNING
            sheriffCandidateRepository.save(existing)
            priorCandidates
        } else {
            val fresh = SheriffCandidate(electionId = electionId, userId = request.actorUserId)
            sheriffCandidateRepository.save(fresh)
            priorCandidates + fresh
        }
        return finishSignupDecision(election, updatedCandidates, context)
    }

    private fun pass(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.SIGNUP)
            return GameActionResult.Rejected("Sign-up period is over")

        val electionId = election.id ?: error("Election has no ID")
        val priorCandidates = sheriffCandidateRepository.findByElectionId(electionId)
        val existing = priorCandidates.firstOrNull { it.userId == request.actorUserId }
        val updatedCandidates: List<SheriffCandidate> = if (existing == null) {
            val fresh = SheriffCandidate(
                electionId = electionId, userId = request.actorUserId, status = CandidateStatus.QUIT
            )
            sheriffCandidateRepository.save(fresh)
            priorCandidates + fresh
        } else {
            if (existing.status == CandidateStatus.RUNNING) {
                existing.status = CandidateStatus.QUIT
                sheriffCandidateRepository.save(existing)
            }
            priorCandidates
        }
        return finishSignupDecision(election, updatedCandidates, context)
    }

    /**
     * After a signUp or pass updates the candidate list, decide whether the
     * SIGNUP sub-phase is complete. The campaign auto-advances to SPEECH once
     * every alive player has either signed up or passed. If everyone passed,
     * skip straight to DAY_DISCUSSION/RESULT_HIDDEN (same dead-end avoidance
     * as startSpeech's empty-candidates branch).
     *
     * Behavioural change (2026-05-11): replaces the host's manual 开始演讲
     * button as the SIGNUP→SPEECH trigger. Players must not see who joined
     * the campaign — only how many — so the host has nothing to base an
     * early-start decision on.
     */
    private fun finishSignupDecision(
        election: SheriffElection,
        updatedCandidates: List<SheriffCandidate>,
        context: GameContext,
    ): GameActionResult {
        val aliveUserIds = context.players.filter { it.alive }.map { it.userId }.toSet()
        val decidedUserIds = updatedCandidates.map { it.userId }.toSet()
        val allDecided = aliveUserIds.all { it in decidedUserIds }

        if (!allDecided) {
            broadcastSignupUpdate(context.gameId)
            return GameActionResult.Success()
        }

        val running = updatedCandidates.filter { it.status == CandidateStatus.RUNNING }
        if (running.isEmpty()) {
            // Nobody ran — same fall-through that startSpeech() uses to avoid
            // a RESULT screen with no winner and no votes.
            context.game.phase = GamePhase.DAY_DISCUSSION
            context.game.subPhase = DaySubPhase.RESULT_HIDDEN.name
            gameRepository.save(context.game)
            broadcastAfterCommit(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name),
            )
            return GameActionResult.Success()
        }
        if (running.size == 1) return electSole(election, running.single().userId, context)

        openSpeech(election, running, context)
        sheriffElectionRepository.save(election)
        broadcastAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SPEECH.name),
        )
        return GameActionResult.Success()
    }

    private fun quit(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.SIGNUP)
            return GameActionResult.Rejected("Sign-up period is over")

        val candidate = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
            .firstOrNull { it.userId == request.actorUserId }
            ?: return GameActionResult.Rejected("Not a candidate")

        candidate.status = CandidateStatus.QUIT
        sheriffCandidateRepository.save(candidate)
        broadcastSignupUpdate(context.gameId)
        return GameActionResult.Success()
    }

    private fun startSpeech(request: GameActionRequest, context: GameContext): GameActionResult {
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can start speeches")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.SIGNUP)
            return GameActionResult.Rejected("Not in SIGNUP sub-phase")

        val candidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
            .filter { it.status == CandidateStatus.RUNNING }

        if (candidates.isEmpty()) {
            // No one ran — sheriff election is over before it starts. There's
            // nothing for the host to dismiss on a RESULT screen, so transition
            // straight to DAY_DISCUSSION/RESULT_HIDDEN. Inline the same write
            // that endResult() performs.
            context.game.phase = GamePhase.DAY_DISCUSSION
            context.game.subPhase = DaySubPhase.RESULT_HIDDEN.name
            gameRepository.save(context.game)
            broadcastAfterCommit(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name),
            )
            return GameActionResult.Success()
        }
        if (candidates.size == 1) return electSole(election, candidates.single().userId, context)

        openSpeech(election, candidates, context)
        sheriffElectionRepository.save(election)
        broadcastAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SPEECH.name)
        )
        return GameActionResult.Success()
    }

    /**
     * Ends the current speech: stops its countdown and moves to the next running
     * candidate, or to VOTING when none is left. Used by a
     * countdown that ran out or was force-ended ([com.werewolf.game.speech.SpeechService]),
     * and when the current speaker quits or is declared out.
     */
    fun advanceToNextSpeaker(context: GameContext, election: SheriffElection) {
        hostTimerService.cancel(context.gameId)

        val order = election.currentSpeechOrder()
        val candidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
        val candidateStatusMap = candidates.associateBy { it.userId }.mapValues { it.value.status }

        // Find the next running candidate, skipping those who have quit
        var nextIdx = election.currentSpeakerIdx + 1
        while (nextIdx < order.size) {
            val nextUserId = order[nextIdx]
            if (candidateStatusMap[nextUserId] == CandidateStatus.RUNNING) {
                break
            }
            nextIdx++
        }

        if (nextIdx >= order.size) {
            // All candidates have spoken (or quit) - move to voting
            election.subPhase = ElectionSubPhase.VOTING
            sheriffElectionRepository.save(election)
            broadcastAfterCommit(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.VOTING.name)
            )
        } else {
            election.currentSpeakerIdx = nextIdx
            sheriffElectionRepository.save(election)
            broadcastAfterCommit(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SPEECH.name)
            )
        }
    }

    /** The candidate whose turn it is to speak, or null (not in SPEECH, order not drawn yet). */
    fun currentSpeakerId(election: SheriffElection): String? {
        if (election.subPhase != ElectionSubPhase.SPEECH || election.currentSpeakerIdx == NO_SPEAKER) return null
        return election.currentSpeechOrder().getOrNull(election.currentSpeakerIdx)
    }

    private fun revealResult(request: GameActionRequest, context: GameContext): GameActionResult {
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can reveal result")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.VOTING)
            return GameActionResult.Rejected("Not in VOTING sub-phase")

        val votes = voteRepository.findByGameIdAndVoteContextAndDayNumber(
            context.gameId, VoteContext.SHERIFF_ELECTION, context.game.dayNumber
        )
        val tally = tally(votes, context)
        val topCandidates = topOf(tally)
        if (topCandidates.isEmpty()) {
            // No effective votes (all abstained or no votes cast)
            val runningCandidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
                .filter { it.status == CandidateStatus.RUNNING }
            if (runningCandidates.isNotEmpty()) {
                val aliveIds = context.players.filter { it.alive }.map { it.userId }.toSet()
                val runningIds = runningCandidates.map { it.userId }.toSet()
                if (runningIds == aliveIds) {
                    // Every alive player ran → nobody was eligible to vote → no sheriff.
                    // Mirror the dead-end avoidance already used by finishSignupDecision/quitCampaign.
                    context.game.phase = GamePhase.DAY_DISCUSSION
                    context.game.subPhase = DaySubPhase.RESULT_HIDDEN.name
                    gameRepository.save(context.game)
                    broadcastAfterCommit(context.gameId,
                        DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name))
                } else if (election.pkCandidateUserIds == null) {
                    // Nobody voted in round 1: the re-vote opens at once, for every running candidate.
                    openRevote(election, runningIds, speak = false, votes, tally, context)
                } else {
                    // Nobody voted in the re-vote either → TIED → host appoints
                    election.subPhase = ElectionSubPhase.TIED
                    sheriffElectionRepository.save(election)
                    broadcastAfterCommit(context.gameId,
                        DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.TIED.name))
                }
            } else {
                // No running candidates at all → RESULT with auto-advance to night
                election.subPhase = ElectionSubPhase.RESULT
                sheriffElectionRepository.save(election)
                broadcastAfterCommit(context.gameId,
                    DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.RESULT.name))
                // Sheriff is shown on the RESULT screen until the host clicks
                // 显示结果 (SHERIFF_END_RESULT) — no auto-timer.
            }
            return GameActionResult.Success()
        }
        if (topCandidates.size == 1) {
            val winnerUserId = topCandidates.first()
            election.subPhase = ElectionSubPhase.RESULT
            election.electedSheriffUserId = winnerUserId
            sheriffElectionRepository.save(election)
            electSheriff(winnerUserId, context)
            actionLogService.recordSheriffResult(
                context.gameId, context.game.dayNumber, winnerUserId, votes, tally,
            )
            broadcastAfterCommit(context.gameId, DomainEvent.SheriffElected(context.gameId, winnerUserId))
            broadcastAfterCommit(context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.RESULT.name))
            // Schedule auto-advance to day discussion (60s)
            // Sheriff is shown on the RESULT screen until the host clicks
            // 显示结果 (SHERIFF_END_RESULT) — no auto-timer.
        } else if (election.pkCandidateUserIds == null) {
            openRevote(election, topCandidates, speak = true, votes, tally, context)
        } else {
            // A second tie: the host appoints one of the candidates tied in the re-vote.
            election.subPhase = ElectionSubPhase.TIED
            sheriffElectionRepository.save(election)
            broadcastAfterCommit(context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.TIED.name))
        }
        return GameActionResult.Success()
    }

    /**
     * Round 1 ended with no winner, as the exile vote's first tie: it is logged with no winner and
     * its votes are deleted. The tied candidates speak again in seat order ([speak]), then the same
     * voters vote again, only for them. Nobody voted at all: no speeches, the re-vote opens at once.
     */
    private fun openRevote(
        election: SheriffElection, pool: Collection<String>, speak: Boolean,
        votes: List<Vote>, tally: Map<String, Int>, context: GameContext,
    ) {
        actionLogService.recordSheriffResult(context.gameId, context.game.dayNumber, null, votes, tally, revote = true)
        voteRepository.deleteAll(votes)
        election.pkCandidateUserIds = pool.sortedBy { context.playerById(it)?.seatIndex ?: Int.MAX_VALUE }.joinToString(",")
        election.subPhase = if (speak) ElectionSubPhase.SPEECH else ElectionSubPhase.VOTING
        election.currentSpeakerIdx = 0
        sheriffElectionRepository.save(election)
        broadcastAfterCommit(context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, election.subPhase.name))
    }

    /** In round 2 only the re-vote's candidates are still in the race; in round 1 everyone is. */
    private fun inRound(election: SheriffElection, userId: String): Boolean =
        election.pkCandidateUserIds == null || userId in election.pkCandidates()

    private fun appoint(request: GameActionRequest, context: GameContext): GameActionResult {
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can appoint sheriff")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.TIED)
            return GameActionResult.Rejected("Not in TIED sub-phase")

        val targetUserId = request.targetUserId
            ?: return GameActionResult.Rejected("targetUserId required")
        val candidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
        if (candidates.none { it.userId == targetUserId && it.status == CandidateStatus.RUNNING })
            return GameActionResult.Rejected("Target is not a running candidate")
        if (!inRound(election, targetUserId))
            return GameActionResult.Rejected("Target was not in the re-vote")
        // A real tie: only the tied leaders. Zero votes: any running candidate.
        val priorVotes = voteRepository.findByGameIdAndVoteContextAndDayNumber(
            context.gameId, VoteContext.SHERIFF_ELECTION, context.game.dayNumber,
        )
        val leaders = topOf(tally(priorVotes, context))
        if (leaders.isNotEmpty() && targetUserId !in leaders)
            return GameActionResult.Rejected("Target is not one of the tied candidates")

        election.subPhase = ElectionSubPhase.RESULT
        election.electedSheriffUserId = targetUserId
        sheriffElectionRepository.save(election)
        electSheriff(targetUserId, context)

        // Persist the appoint outcome with whatever sheriff-election votes were
        // already cast so the action log shows the host's pick was a tie-break.
        val priorTally = priorVotes.mapNotNull { it.targetUserId }.groupingBy { it }.eachCount()
        actionLogService.recordSheriffResult(
            context.gameId, context.game.dayNumber, targetUserId, priorVotes, priorTally,
        )

        broadcastAfterCommit(context.gameId, DomainEvent.SheriffElected(context.gameId, targetUserId))
        broadcastAfterCommit(context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.RESULT.name))
        // Sheriff is shown on the RESULT screen until the host clicks 显示结果
        // (SHERIFF_END_RESULT) — no auto-timer.
        return GameActionResult.Success()
    }

    /** Sheriff votes per candidate; a vote for a candidate declared out since it was cast counts for no one. */
    private fun tally(votes: List<Vote>, context: GameContext): Map<String, Int> =
        votes.mapNotNull { it.targetUserId }.filter { context.playerById(it)?.alive != false }
            .groupingBy { it }.eachCount()

    private fun topOf(tally: Map<String, Int>): List<String> {
        val max = tally.values.maxOrNull() ?: return emptyList()
        return tally.filterValues { it == max }.keys.toList()
    }

    /**
     * Enter SPEECH. A RANDOM room shuffles the candidates and the first speaks at once.
     * A HOST_DRAW room lists them in seat order; nobody speaks until the host sets the
     * order (SHERIFF_SET_SPEECH_ORDER). Always 2+ candidates: a lone one is elected at once.
     */
    private fun openSpeech(election: SheriffElection, running: List<SheriffCandidate>, context: GameContext) {
        election.subPhase = ElectionSubPhase.SPEECH
        if (context.room.speechOrder() == SheriffSpeechOrder.RANDOM) {
            election.speakingOrder = running.shuffled().joinToString(",") { it.userId }
            election.currentSpeakerIdx = 0
            return
        }
        election.speakingOrder = running.map { it.userId }
            .sortedBy { context.playerById(it)?.seatIndex ?: Int.MAX_VALUE }
            .joinToString(",")
        election.currentSpeakerIdx = NO_SPEAKER
    }

    /**
     * The host drew the first speaker and picked a direction. Clockwise = rising seat
     * numbers, wrapping round; counter-clockwise = falling. Candidates who quit while
     * the host was drawing stay in the order, so the advance skips them as before.
     */
    private fun setSpeechOrder(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.room.speechOrder() == SheriffSpeechOrder.RANDOM)
            return GameActionResult.Rejected("This room uses a random speech order")
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can set the speech order")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (context.game.phase != GamePhase.SHERIFF_ELECTION || election.subPhase != ElectionSubPhase.SPEECH ||
            election.currentSpeakerIdx != NO_SPEAKER
        ) return GameActionResult.Rejected("Speech order can only be set before the first speech")
        val clockwise = when (request.payload["direction"]) {
            "CLOCKWISE" -> true
            "COUNTER_CLOCKWISE" -> false
            else -> return GameActionResult.Rejected("direction must be CLOCKWISE or COUNTER_CLOCKWISE")
        }
        val startId = request.targetUserId ?: return GameActionResult.Rejected("targetUserId required")
        val order = election.speakingOrder?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val running = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
            .filter { it.status == CandidateStatus.RUNNING }.map { it.userId }.toSet()
        if (startId !in order || startId !in running)
            return GameActionResult.Rejected("That player is no longer running")

        val seats = order.sortedBy { context.playerById(it)?.seatIndex ?: Int.MAX_VALUE }
        val ring = if (clockwise) seats else seats.reversed()
        val i = ring.indexOf(startId)
        election.speakingOrder = (ring.drop(i) + ring.take(i)).joinToString(",")
        election.currentSpeakerIdx = 0
        sheriffElectionRepository.save(election)
        broadcastAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SPEECH.name)
        )
        return GameActionResult.Success()
    }

    /** The only candidate still running, or null when there are more (or none). */
    private fun soleRunner(election: SheriffElection): String? =
        sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
            .filter { it.status == CandidateStatus.RUNNING && inRound(election, it.userId) }.map { it.userId }.singleOrNull()

    /**
     * One candidate left (only one ran, or the rest quit): elected at once — no speech
     * still to come, no vote. Lands on RESULT like a voted win; the host dismisses it.
     */
    private fun electSole(election: SheriffElection, winnerUserId: String, context: GameContext): GameActionResult {
        hostTimerService.cancel(context.gameId)
        election.subPhase = ElectionSubPhase.RESULT
        election.electedSheriffUserId = winnerUserId
        sheriffElectionRepository.save(election)
        electSheriff(winnerUserId, context)
        // One entry with zero votes, so the review reads it as elected (an empty tally means host-appointed).
        actionLogService.recordSheriffResult(
            context.gameId, context.game.dayNumber, winnerUserId, emptyList(), mapOf(winnerUserId to 0),
        )
        broadcastAfterCommit(context.gameId, DomainEvent.SheriffElected(context.gameId, winnerUserId))
        broadcastAfterCommit(context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.RESULT.name))
        return GameActionResult.Success()
    }

    private fun electSheriff(winnerUserId: String, context: GameContext) {
        context.game.sheriffUserId = winnerUserId
        gameRepository.save(context.game)
        gamePlayerRepository.findByGameIdAndUserId(context.gameId, winnerUserId).ifPresent {
            it.sheriff = true; gamePlayerRepository.save(it)
        }
    }

    private fun quitCampaign(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.SPEECH)
            return GameActionResult.Rejected("Not in SPEECH sub-phase")

        val electionId = election.id ?: error("Election has no ID")
        val candidate = sheriffCandidateRepository.findByElectionId(electionId)
            .firstOrNull { it.userId == request.actorUserId }
            ?: return GameActionResult.Rejected("Not a candidate")
        if (!inRound(election, request.actorUserId))
            return GameActionResult.Rejected("Only a tied candidate can withdraw now")

        val wasSpeaking = currentSpeakerId(election) == request.actorUserId
        candidate.status = CandidateStatus.QUIT
        sheriffCandidateRepository.save(candidate)
        if (endCampaignIfNoneRunning(context, election)) return GameActionResult.Success()
        soleRunner(election)?.let { return electSole(election, it, context) }
        // The speaker quit mid-speech: the next candidate is up, no host action needed.
        if (wasSpeaking) { advanceToNextSpeaker(context, election); return GameActionResult.Success() }

        broadcastAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SPEECH.name)
        )
        return GameActionResult.Success()
    }

    /**
     * The host declared [userId] out mid-campaign (HostDeclareOutService; the player is
     * already dead): they quit like a 退水, and their own sheriff vote is dropped. In
     * SIGNUP their decision is no longer awaited, so the sign-up may now complete.
     */
    fun onPlayerDeclaredOut(context: GameContext, userId: String) {
        val election = context.election ?: return
        val electionId = election.id ?: error("Election has no ID")
        val candidates = sheriffCandidateRepository.findByElectionId(electionId)
        val wasSpeaking = currentSpeakerId(election) == userId
        candidates.firstOrNull { it.userId == userId && it.status == CandidateStatus.RUNNING }?.let {
            it.status = CandidateStatus.QUIT
            sheriffCandidateRepository.save(it)
        }
        voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            context.gameId, VoteContext.SHERIFF_ELECTION, context.game.dayNumber, userId
        ).ifPresent { voteRepository.delete(it) }
        // Past SIGNUP, losing the last running candidate would leave nobody to vote for or appoint.
        when (election.subPhase) {
            ElectionSubPhase.SIGNUP -> finishSignupDecision(election, candidates, context)
            // The sheriff is chosen: only losing that winner can cut the RESULT card short. A lone
            // election from sign-up has no speaking order, so the check below would always fire.
            ElectionSubPhase.RESULT ->
                if (userId == election.electedSheriffUserId) endCampaignIfNoneRunning(context, election)
            else ->
                if (!endCampaignIfNoneRunning(context, election) && election.subPhase == ElectionSubPhase.SPEECH) {
                    val sole = soleRunner(election)
                    if (sole != null) electSole(election, sole, context)
                    else if (wasSpeaking) advanceToNextSpeaker(context, election)
                }
        }
    }

    /** No running candidate left in the speaking order → straight to DAY_DISCUSSION/RESULT_HIDDEN. */
    private fun endCampaignIfNoneRunning(context: GameContext, election: SheriffElection): Boolean {
        val electionId = election.id ?: error("Election has no ID")
        // If no running candidates remain in the speaking order, skip to night
        val speakingOrderIds = election.currentSpeechOrder()
        val allCandidates = sheriffCandidateRepository.findByElectionId(electionId)
        val anyRunningLeft = allCandidates.any { it.status == CandidateStatus.RUNNING && speakingOrderIds.contains(it.userId) }
        if (!anyRunningLeft) {
            hostTimerService.cancel(context.gameId)
            // No running candidates remain — mirrors startSpeech's empty-candidates
            // branch: advance straight to DAY_DISCUSSION/RESULT_HIDDEN instead of
            // landing on SHERIFF_ELECTION/RESULT. The RESULT screen would show an
            // empty winner card and empty tally (no sheriff was elected), leaving
            // the host with nothing to dismiss — a dead-end (game 18 / room 22,
            // 2026-05-09). endResult() performs the identical write; inline it here.
            context.game.phase = GamePhase.DAY_DISCUSSION
            context.game.subPhase = DaySubPhase.RESULT_HIDDEN.name
            gameRepository.save(context.game)
            broadcastAfterCommit(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name),
            )
            return true
        }
        return false
    }

    private fun vote(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.alivePlayerById(request.actorUserId) == null)
            return GameActionResult.Rejected("Dead players cannot vote")
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.VOTING)
            return GameActionResult.Rejected("Not in VOTING sub-phase")

        val candidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
        val speakingOrderIds = election.speakingOrder?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val myCandidate = candidates.firstOrNull { it.userId == request.actorUserId }
        if (myCandidate?.status == CandidateStatus.RUNNING)
            return GameActionResult.Rejected("Candidates cannot vote for sheriff")
        if (myCandidate?.status == CandidateStatus.QUIT && speakingOrderIds.contains(request.actorUserId))
            return GameActionResult.Rejected("You quit the campaign and cannot vote")

        val targetUserId = request.targetUserId
            ?: return GameActionResult.Rejected("targetUserId required for SHERIFF_VOTE")
        if (targetUserId == request.actorUserId)
            return GameActionResult.Rejected("Cannot vote for yourself")
        if (candidates.none { it.userId == targetUserId && it.status == CandidateStatus.RUNNING })
            return GameActionResult.Rejected("Target is not a running candidate")
        if (!inRound(election, targetUserId))
            return GameActionResult.Rejected("Target is not in the re-vote")

        upsertVote(context.gameId, context.game.dayNumber, request.actorUserId, targetUserId)
        broadcastVotingUpdate(context.gameId)
        return GameActionResult.Success()
    }

    private fun abstain(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.alivePlayerById(request.actorUserId) == null)
            return GameActionResult.Rejected("Dead players cannot vote")
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Not in SHERIFF_ELECTION phase")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.VOTING)
            return GameActionResult.Rejected("Not in VOTING sub-phase")

        val candidates = sheriffCandidateRepository.findByElectionId(election.id ?: error("Election has no ID"))
        val speakingOrderIds = election.speakingOrder?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val myCandidate = candidates.firstOrNull { it.userId == request.actorUserId }
        if (myCandidate?.status == CandidateStatus.RUNNING)
            return GameActionResult.Rejected("Candidates cannot vote for sheriff")
        if (myCandidate?.status == CandidateStatus.QUIT && speakingOrderIds.contains(request.actorUserId))
            return GameActionResult.Rejected("You quit the campaign and cannot vote")

        upsertVote(context.gameId, context.game.dayNumber, request.actorUserId, null)
        broadcastVotingUpdate(context.gameId)
        return GameActionResult.Success()
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private fun upsertVote(gameId: Int, dayNumber: Int, voterUserId: String, targetUserId: String?) {
        val existing = voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, dayNumber, voterUserId
        ).orElse(null)
        if (existing != null) {
            existing.targetUserId = targetUserId
            voteRepository.save(existing)
        } else {
            voteRepository.save(
                Vote(
                    gameId = gameId,
                    voteContext = VoteContext.SHERIFF_ELECTION,
                    dayNumber = dayNumber,
                    voterUserId = voterUserId,
                    targetUserId = targetUserId,
                )
            )
        }
    }

    private fun broadcastSignupUpdate(gameId: Int) {
        broadcastAfterCommit(
            gameId,
            DomainEvent.PhaseChanged(gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.SIGNUP.name)
        )
    }

    private fun broadcastVotingUpdate(gameId: Int) {
        broadcastAfterCommit(
            gameId,
            DomainEvent.PhaseChanged(gameId, GamePhase.SHERIFF_ELECTION, ElectionSubPhase.VOTING.name)
        )
    }

    private fun buildResult(
        gameId: Int,
        game: Game,
        candidates: List<SheriffCandidate>,
        userMap: Map<String, User>,
        playerMap: Map<String, GamePlayer>,
    ): Map<String, Any?> {
        val votes = voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, game.dayNumber
        )
        val voterUserMap = userRepository.findAllById(votes.map { it.voterUserId }).associateBy { it.userId }
        val sheriffUser = game.sheriffUserId?.let { userMap[it] ?: voterUserMap[it] }

        val tally = candidates.filter { it.status == CandidateStatus.RUNNING }.map { c ->
            val votersForC = votes.filter { it.targetUserId == c.userId }
            mapOf(
                "candidateId" to c.userId,
                "nickname" to (userMap[c.userId]?.nickname ?: c.userId),
                "seatIndex" to playerMap[c.userId]?.seatIndex,
                "votes" to votersForC.size,
                "voters" to votersForC.map { v ->
                    val vUser = voterUserMap[v.voterUserId]
                    mapOf(
                        "userId" to v.voterUserId,
                        "nickname" to (vUser?.nickname ?: v.voterUserId),
                        "avatar" to vUser?.avatarUrl,
                        "seatIndex" to (playerMap[v.voterUserId]?.seatIndex ?: 0),
                    )
                },
            )
        }

        val abstainVotes = votes.filter { it.targetUserId == null }
        return mapOf(
            "sheriffId" to game.sheriffUserId,
            "sheriffNickname" to (sheriffUser?.nickname ?: game.sheriffUserId ?: ""),
            "sheriffAvatar" to sheriffUser?.avatarUrl,
            "tally" to tally,
            "abstainCount" to abstainVotes.size,
            "abstainVoters" to abstainVotes.map { v ->
                val vUser = voterUserMap[v.voterUserId]
                mapOf(
                    "userId" to v.voterUserId,
                    "nickname" to (vUser?.nickname ?: v.voterUserId),
                    "avatar" to vUser?.avatarUrl,
                    "seatIndex" to (playerMap[v.voterUserId]?.seatIndex ?: 0),
                )
            },
        )
    }

    /**
     * Host action: dismiss the SHERIFF_ELECTION/RESULT screen and advance to
     * DAY_DISCUSSION/RESULT_HIDDEN. Bound to the 显示结果 button on the host's
     * sheriff RESULT view; replaces the old 60s auto-timer.
     *
     * Lands on RESULT_HIDDEN, not RESULT_REVEALED — the host still needs to
     * click REVEAL_NIGHT_RESULT next to flip deaths into RESULT_REVEALED and
     * apply the deferred N1 kills. This preserves the traditional 狼人杀
     * cadence: sheriff election runs BEFORE the death announcement so N1
     * victims could 上警 and use 挡刀 / 撕牌 tactics.
     */
    private fun endResult(request: GameActionRequest, context: GameContext): GameActionResult {
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can dismiss the sheriff result")
        val election = context.election ?: return GameActionResult.Rejected("No election in progress")
        if (election.subPhase != ElectionSubPhase.RESULT)
            return GameActionResult.Rejected("Not in sheriff RESULT sub-phase")
        if (context.game.phase != GamePhase.SHERIFF_ELECTION)
            return GameActionResult.Rejected("Game is not in SHERIFF_ELECTION phase")

        context.game.phase = GamePhase.DAY_DISCUSSION
        context.game.subPhase = DaySubPhase.RESULT_HIDDEN.name
        gameRepository.save(context.game)
        broadcastAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_HIDDEN.name),
        )
        return GameActionResult.Success()
    }

    /**
     * Broadcast a game event so it lands AFTER the surrounding @Transactional commits.
     *
     * Sheriff-election state (`election.subPhase`, candidate status, votes) lives in
     * SheriffElection / SheriffCandidate / Vote rows that this service writes inside
     * `@Transactional handle()`. If we publish the PhaseChanged STOMP frame
     * immediately, fast clients (e.g. CI shard 3, observed 2026-04-30) read
     * `/api/game/{id}/state` in their own short read tx before the outer write tx
     * commits, get the *prior* sub-phase, and the test loop spins until timeout.
     *
     * Same shape PR #67 fixed for `GamePhasePipeline.dayAdvance`. When called
     * outside an active tx (e.g. from a coroutine that already committed), fall
     * through to an immediate broadcast.
     */
    private fun broadcastAfterCommit(gameId: Int, event: DomainEvent) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() {
                    stompPublisher.broadcastGame(gameId, event)
                }
            })
        } else {
            stompPublisher.broadcastGame(gameId, event)
        }
    }

    companion object {
        /** currentSpeakerIdx while the host has not yet set the speech order. */
        const val NO_SPEAKER = -1
    }
}

private fun Room.speechOrder(): SheriffSpeechOrder = config?.sheriffSpeechOrder ?: SheriffSpeechOrder.RANDOM
