package com.werewolf.support

import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import org.springframework.stereotype.Component

/**
 * Test shortcut for tests whose subject is not the speeches: marks the day's speeches as
 * done, so the host may start the vote. The real flow (set the order, start and end each
 * speech) is covered by SpeechFlowIntegrationTest.
 */
@Component
class DaySpeeches(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
) {
    fun finish(gameId: Int) {
        val game = gameRepository.findById(gameId).orElseThrow()
        val order = gamePlayerRepository.findByGameId(gameId).filter { it.alive }.sortedBy { it.seatIndex }.map { it.userId }
        game.speechOrder = order.joinToString(",")
        game.speechIdx = order.size
        gameRepository.save(game)
    }
}
