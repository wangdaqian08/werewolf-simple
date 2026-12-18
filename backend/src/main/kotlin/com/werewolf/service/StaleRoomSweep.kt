package com.werewolf.service

import com.werewolf.model.RoomStatus
import com.werewolf.repository.RoomRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * Closes WAITING rooms nobody has used for `werewolf.rooms.stale-after-hours`. Otherwise they
 * wait forever — only the last member tapping Leave closes a room, and a
 * backend restart turns a mid-game room back into WAITING — and each one keeps
 * its 3-digit code and shows up in members' lobby Rejoin. Prod had 63 such
 * rooms. Cards chosen in them go back to their owners and role picks are
 * refunded by [PerkRefundSweep] on the same 24h clock. Runs at startup and then hourly (fixedDelay).
 */
@Component
class StaleRoomSweep(
    private val roomRepository: RoomRepository,
    @Value("\${werewolf.rooms.stale-after-hours}") private val staleAfterHours: Long,
) {
    private val log = LoggerFactory.getLogger(StaleRoomSweep::class.java)

    @Scheduled(fixedDelayString = "\${werewolf.rooms.sweep-interval-ms}")
    @Transactional
    fun closeStaleRooms() {
        val now = LocalDateTime.now()
        val stale = roomRepository.findWaitingIdleSince(now.minusHours(staleAfterHours))
        if (stale.isEmpty()) return
        stale.forEach {
            it.status = RoomStatus.CLOSED
            it.closedAt = now
        }
        roomRepository.saveAll(stale)
        log.info("[room-sweep] closed {} stale waiting rooms: {}", stale.size, stale.map { it.roomCode })
    }
}
