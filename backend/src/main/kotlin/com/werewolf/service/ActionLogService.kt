package com.werewolf.service

import com.werewolf.dto.ActionLogEntryDto
import com.werewolf.model.GameEvent
import com.werewolf.model.Vote
import com.werewolf.repository.GameEventRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.UserRepository
import org.springframework.stereotype.Service
import tools.jackson.module.kotlin.jacksonObjectMapper

@Service
class ActionLogService(
    private val gameEventRepository: GameEventRepository,
    private val userRepository: UserRepository,
    private val gamePlayerRepository: GamePlayerRepository,
) {
    private val mapper = jacksonObjectMapper()
    private val nightAndShotTypes = setOf("NIGHT_DEATH", "HUNTER_SHOT", "CHARM_DEATH")

    fun recordNightDeaths(gameId: Int, dayNumber: Int, killedIds: List<String>) {
        if (killedIds.isEmpty()) return
        val users = userRepository.findAllById(killedIds).associateBy { it.userId }
        val players = gamePlayerRepository.findByGameId(gameId).associateBy { it.userId }
        killedIds.forEach { userId ->
            val payload = mapOf(
                "dayNumber"  to dayNumber,
                "userId"     to userId,
                "nickname"   to (users[userId]?.nickname ?: userId),
                "seatIndex"  to (players[userId]?.seatIndex ?: 0),
            )
            gameEventRepository.save(
                GameEvent(
                    gameId       = gameId,
                    eventType    = "NIGHT_DEATH",
                    message      = mapper.writeValueAsString(payload),
                    targetUserId = userId,
                )
            )
        }
    }

    fun recordVoteResult(
        gameId: Int,
        dayNumber: Int,
        votes: List<Vote>,
        tally: Map<String, Double>,
        sheriffUserId: String?,
        eliminatedUserId: String?,
        revote: Boolean = false,
    ) {
        val allUserIds = (votes.map { it.voterUserId } +
                votes.mapNotNull { it.targetUserId } +
                listOfNotNull(eliminatedUserId)).distinct()
        val users = userRepository.findAllById(allUserIds).associateBy { it.userId }
        val players = gamePlayerRepository.findByGameId(gameId).associateBy { it.userId }

        val tallyList = tally.entries
            .sortedByDescending { it.value }
            .map { (targetId, count) ->
                val voters = votes
                    .filter { it.targetUserId == targetId }
                    .map { v ->
                        mapOf(
                            "userId"    to v.voterUserId,
                            "nickname"  to (users[v.voterUserId]?.nickname ?: v.voterUserId),
                            "seatIndex" to (players[v.voterUserId]?.seatIndex ?: 0),
                        )
                    }
                mapOf(
                    "userId"    to targetId,
                    "nickname"  to (users[targetId]?.nickname ?: targetId),
                    "seatIndex" to (players[targetId]?.seatIndex ?: 0),
                    "votes"     to count,
                    "voters"    to voters,
                )
            }

        val abstainVoters = votes
            .filter { it.targetUserId == null }
            .map { v ->
                mapOf(
                    "userId"    to v.voterUserId,
                    "nickname"  to (users[v.voterUserId]?.nickname ?: v.voterUserId),
                    "seatIndex" to (players[v.voterUserId]?.seatIndex ?: 0),
                )
            }

        val payload = mapOf(
            "dayNumber"           to dayNumber,
            "tally"               to tallyList,
            "eliminatedUserId"    to eliminatedUserId,
            "eliminatedNickname"  to eliminatedUserId?.let { users[it]?.nickname ?: it },
            "eliminatedSeatIndex" to eliminatedUserId?.let { players[it]?.seatIndex },
            "abstainCount"        to abstainVoters.size,
            "abstainVoters"       to abstainVoters,
        ) + revoteBallots(revote, votes)
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "VOTE_RESULT",
                message      = mapper.writeValueAsString(payload),
                targetUserId = eliminatedUserId,
            )
        )
    }

    /**
     * A round that a re-vote follows ([revote]) has its vote rows deleted when the re-vote opens:
     * its entry keeps every ballot (also one for a player declared out since), for 本局VIP (對局傾向).
     */
    private fun revoteBallots(revote: Boolean, votes: List<Vote>): Map<String, Any> =
        if (!revote) emptyMap()
        else mapOf("revote" to true, "ballots" to votes.map { mapOf("voterUserId" to it.voterUserId, "targetUserId" to it.targetUserId) })

    fun recordHunterShot(gameId: Int, dayNumber: Int, hunterUserId: String, targetUserId: String) {
        val users = userRepository.findAllById(listOf(hunterUserId, targetUserId)).associateBy { it.userId }
        val players = gamePlayerRepository.findByGameId(gameId).associateBy { it.userId }
        val payload = mapOf(
            "dayNumber"       to dayNumber,
            "hunterUserId"    to hunterUserId,
            "hunterNickname"  to (users[hunterUserId]?.nickname ?: hunterUserId),
            "hunterSeatIndex" to (players[hunterUserId]?.seatIndex ?: 0),
            "targetUserId"    to targetUserId,
            "targetNickname"  to (users[targetUserId]?.nickname ?: targetUserId),
            "targetSeatIndex" to (players[targetUserId]?.seatIndex ?: 0),
        )
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "HUNTER_SHOT",
                message      = mapper.writeValueAsString(payload),
                targetUserId = targetUserId,
            )
        )
    }

    fun recordCharmDeath(gameId: Int, dayNumber: Int, wolfBeautyUserId: String, victimUserId: String) {
        val users = userRepository.findAllById(listOf(wolfBeautyUserId, victimUserId)).associateBy { it.userId }
        val players = gamePlayerRepository.findByGameId(gameId).associateBy { it.userId }
        val payload = mapOf(
            "dayNumber"        to dayNumber,
            "wolfBeautyUserId" to wolfBeautyUserId,
            "beautyNickname"   to (users[wolfBeautyUserId]?.nickname ?: wolfBeautyUserId),
            "beautySeatIndex"  to (players[wolfBeautyUserId]?.seatIndex ?: 0),
            "victimUserId"     to victimUserId,
            "victimNickname"   to (users[victimUserId]?.nickname ?: victimUserId),
            "victimSeatIndex"  to (players[victimUserId]?.seatIndex ?: 0),
        )
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "CHARM_DEATH",
                message      = mapper.writeValueAsString(payload),
                targetUserId = victimUserId,
            )
        )
    }

    /** [toUserId] null = the badge was destroyed. */
    fun recordBadgeHandover(gameId: Int, dayNumber: Int, fromUserId: String, toUserId: String?) {
        val seats = gamePlayerRepository.findByGameId(gameId).associate { it.userId to it.seatIndex }
        val payload = mapOf(
            "dayNumber"     to dayNumber,
            "fromUserId"    to fromUserId,
            "fromSeatIndex" to seats[fromUserId],
            "toUserId"      to toUserId,
            "toSeatIndex"   to toUserId?.let(seats::get),
        )
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "BADGE_HANDOVER",
                message      = mapper.writeValueAsString(payload),
                targetUserId = toUserId,
            )
        )
    }

    fun recordSheriffResult(
        gameId: Int,
        dayNumber: Int,
        winnerUserId: String?,
        votes: List<Vote>,
        tally: Map<String, Int>,
        revote: Boolean = false,
    ) {
        val allUserIds = (votes.map { it.voterUserId } +
                votes.mapNotNull { it.targetUserId } +
                listOfNotNull(winnerUserId)).distinct()
        val users = userRepository.findAllById(allUserIds).associateBy { it.userId }
        val players = gamePlayerRepository.findByGameId(gameId).associateBy { it.userId }

        val tallyList = tally.entries
            .sortedByDescending { it.value }
            .map { (targetId, count) ->
                val voters = votes
                    .filter { it.targetUserId == targetId }
                    .map { v ->
                        mapOf(
                            "userId"    to v.voterUserId,
                            "nickname"  to (users[v.voterUserId]?.nickname ?: v.voterUserId),
                            "seatIndex" to (players[v.voterUserId]?.seatIndex ?: 0),
                        )
                    }
                mapOf(
                    "userId"    to targetId,
                    "nickname"  to (users[targetId]?.nickname ?: targetId),
                    "seatIndex" to (players[targetId]?.seatIndex ?: 0),
                    "votes"     to count,
                    "voters"    to voters,
                )
            }

        val abstainVoters = votes
            .filter { it.targetUserId == null }
            .map { v ->
                mapOf(
                    "userId"    to v.voterUserId,
                    "nickname"  to (users[v.voterUserId]?.nickname ?: v.voterUserId),
                    "seatIndex" to (players[v.voterUserId]?.seatIndex ?: 0),
                )
            }

        val payload = mapOf(
            "dayNumber"        to dayNumber,
            "tally"            to tallyList,
            "winnerUserId"     to winnerUserId,
            "winnerNickname"   to winnerUserId?.let { users[it]?.nickname ?: it },
            "winnerSeatIndex"  to winnerUserId?.let { players[it]?.seatIndex },
            "abstainCount"     to abstainVoters.size,
            "abstainVoters"    to abstainVoters,
        ) + revoteBallots(revote, votes)
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "SHERIFF_RESULT",
                message      = mapper.writeValueAsString(payload),
                targetUserId = winnerUserId,
            )
        )
    }

    /**
     * Who went out on [dayNumber] by the night, a shot or a 殉情 (NIGHT_DEATH, HUNTER_SHOT, CHARM_DEATH).
     * Asked before the day's first speech, that is "last night's dead": the dawn list plus anyone a
     * night-killed hunter or 黑狼王 took along at dawn. A player declared out or lost to a duel is not in it.
     * Later in the day the shots after a vote are in it too, so do not ask then.
     */
    fun nightAndShotDeaths(gameId: Int, dayNumber: Int): Set<String> =
        gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)
            .filter { it.eventType in nightAndShotTypes && (mapper.readValue(it.message, Map::class.java)["dayNumber"] as? Number)?.toInt() == dayNumber }
            .mapNotNullTo(mutableSetOf()) { it.targetUserId }

    /** The day speech order, as seat numbers in speaking order. */
    fun recordSpeechOrder(gameId: Int, dayNumber: Int, seats: List<Int>) {
        val payload = mapOf("dayNumber" to dayNumber, "seats" to seats)
        gameEventRepository.save(
            GameEvent(gameId = gameId, eventType = "SPEECH_ORDER", message = mapper.writeValueAsString(payload))
        )
    }

    fun recordDeclaredOut(gameId: Int, dayNumber: Int, userId: String, nickname: String, seatIndex: Int) {
        val payload = mapOf("dayNumber" to dayNumber, "userId" to userId, "nickname" to nickname, "seatIndex" to seatIndex)
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "DECLARED_OUT",
                message      = mapper.writeValueAsString(payload),
                targetUserId = userId,
            )
        )
    }

    fun recordSelfDestruct(
        gameId: Int,
        dayNumber: Int,
        userId: String,
        nickname: String,
        seatIndex: Int,
        takenUserId: String? = null,
        takenNickname: String? = null,
        takenSeatIndex: Int? = null,
    ) {
        val payload = buildMap {
            put("dayNumber", dayNumber)
            put("userId", userId)
            put("nickname", nickname)
            put("seatIndex", seatIndex)
            if (takenUserId != null) {
                put("takenUserId", takenUserId)
                put("takenNickname", takenNickname)
                put("takenSeatIndex", takenSeatIndex)
            }
        }
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "SELF_DESTRUCT",
                message      = mapper.writeValueAsString(payload),
                targetUserId = userId,
            )
        )
    }

    fun recordKnightDuel(
        gameId: Int,
        dayNumber: Int,
        knightUserId: String,
        knightNickname: String,
        knightSeatIndex: Int,
        targetUserId: String,
        targetNickname: String,
        targetSeatIndex: Int,
        targetIsWolf: Boolean,
    ) {
        val payload = mapOf(
            "dayNumber" to dayNumber,
            "knightUserId" to knightUserId,
            "knightNickname" to knightNickname,
            "knightSeatIndex" to knightSeatIndex,
            "targetUserId" to targetUserId,
            "targetNickname" to targetNickname,
            "targetSeatIndex" to targetSeatIndex,
            "targetIsWolf" to targetIsWolf,
        )
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "KNIGHT_DUEL",
                message      = mapper.writeValueAsString(payload),
                targetUserId = knightUserId,
            )
        )
    }

    fun recordIdiotReveal(gameId: Int, dayNumber: Int, userId: String) {
        val user = userRepository.findById(userId).orElse(null)
        val player = gamePlayerRepository.findByGameIdAndUserId(gameId, userId).orElse(null)
        val payload = mapOf(
            "dayNumber" to dayNumber,
            "userId"    to userId,
            "nickname"  to (user?.nickname ?: userId),
            "seatIndex" to (player?.seatIndex ?: 0),
        )
        gameEventRepository.save(
            GameEvent(
                gameId       = gameId,
                eventType    = "IDIOT_REVEAL",
                message      = mapper.writeValueAsString(payload),
                targetUserId = userId,
            )
        )
    }

    /** Players of this game only, like the review and the /topic/game subscription. */
    fun getLog(gameId: Int, userId: String): List<ActionLogEntryDto> {
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, userId))
            throw ReviewForbiddenException("Only players of this game can see its log")
        val events = gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)
        fun day(e: GameEvent) = (mapper.readValue(e.message, Map::class.java)["dayNumber"] as? Number)?.toInt()
        val nightDeaths = events.filter { it.eventType == "NIGHT_DEATH" }.map { day(it) to it.targetUserId }.toSet()
        // W11/W14: a night 殉情 (victim in that dawn's NIGHT_DEATH list) must not reveal its cause or the 狼美人; a day one is public (Q13).
        return events.filterNot { it.eventType == "CHARM_DEATH" && (day(it) to it.targetUserId) in nightDeaths }.map { e ->
            ActionLogEntryDto(
                id           = e.id ?: 0,
                eventType    = e.eventType,
                message      = e.message,
                targetUserId = e.targetUserId,
                createdAt    = e.createdAt?.toString(),
            )
        }
    }
}
