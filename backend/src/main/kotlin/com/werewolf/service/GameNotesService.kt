package com.werewolf.service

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

    /** Writes today's note on [targetUserId]; earlier days cannot be changed. Blank text removes it. */
    fun save(gameId: Int, userId: String, targetUserId: String, text: String): PlayerNote {
        requirePlayer(gameId, userId)
        if (targetUserId == userId) throw NoteRejectedException("Cannot write a note on yourself")
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, targetUserId))
            throw NoteRejectedException("Target is not in this game")
        if (text.length > maxLength) throw NoteRejectedException("Note is longer than $maxLength characters")
        val game = gameRepository.findById(gameId).orElse(null) ?: throw GameNotFoundException(gameId)
        val mine = notes.computeIfAbsent(Key(gameId, userId)) { ConcurrentHashMap() }
        val slot = targetUserId to game.dayNumber
        if (text.isBlank()) mine.remove(slot) else mine[slot] = text
        return PlayerNote(targetUserId, game.dayNumber, text)
    }

    private fun requirePlayer(gameId: Int, userId: String) {
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, userId))
            throw ReviewForbiddenException("Not a player in this game")
    }
}
