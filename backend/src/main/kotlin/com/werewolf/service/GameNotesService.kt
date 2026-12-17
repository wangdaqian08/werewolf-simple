package com.werewolf.service

import com.werewolf.model.GamePhase
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

data class PlayerNote(val targetUserId: String, val dayNumber: Int, val text: String)

class NoteRejectedException(message: String) : RuntimeException(message)

/**
 * A player's private notes on the other players, one per target per day. Only the author reads them.
 * shortcut: kept in memory, lost on restart and never evicted (a few KB per game);
 * move to a table when notes must survive a restart.
 */
@Service
class GameNotesService(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    @Value("\${werewolf.notes.max-length}") private val maxLength: Int,
) {
    private data class Key(val gameId: Int, val authorUserId: String)

    private val notes = ConcurrentHashMap<Key, ConcurrentHashMap<Pair<String, Int>, String>>()

    fun list(gameId: Int, userId: String): List<PlayerNote> {
        requirePlayer(gameId, userId)
        return notes[Key(gameId, userId)].orEmpty()
            .map { (k, text) -> PlayerNote(k.first, k.second, text) }
            .sortedWith(compareBy({ it.targetUserId }, { it.dayNumber }))
    }

    /**
     * Writes the note of [dayNumber] on [targetUserId]. Blank text removes it.
     * [dayNumber] is the day the text was written on, sent by the client: today, or the day that
     * just ended while the night after it runs (a save sent as the day view closed can arrive
     * after the day number went up). No other day can be written.
     */
    fun save(gameId: Int, userId: String, targetUserId: String, text: String, dayNumber: Int): PlayerNote {
        requirePlayer(gameId, userId)
        if (targetUserId == userId) throw NoteRejectedException("Cannot write a note on yourself")
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, targetUserId))
            throw NoteRejectedException("Target is not in this game")
        if (text.length > maxLength) throw NoteRejectedException("Note is longer than $maxLength characters")
        val game = gameRepository.findById(gameId).orElse(null) ?: throw GameNotFoundException(gameId)
        val justEnded = dayNumber == game.dayNumber - 1 && game.phase == GamePhase.NIGHT
        if (dayNumber != game.dayNumber && !justEnded)
            throw NoteRejectedException("Day $dayNumber cannot be written now (game day ${game.dayNumber})")
        val mine = notes.computeIfAbsent(Key(gameId, userId)) { ConcurrentHashMap() }
        val slot = targetUserId to dayNumber
        if (text.isBlank()) mine.remove(slot) else mine[slot] = text
        return PlayerNote(targetUserId, dayNumber, text)
    }

    private fun requirePlayer(gameId: Int, userId: String) {
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, userId))
            throw ReviewForbiddenException("Not a player in this game")
    }
}
