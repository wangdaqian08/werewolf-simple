package com.werewolf.controller

import com.werewolf.config.PaymentProperties
import com.werewolf.config.RewardProperties
import com.werewolf.dto.HelpFacts
import com.werewolf.dto.HelpRefund
import com.werewolf.service.PerkService
import com.werewolf.service.RewardBreakdown
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

/** Public numbers for the 功能介紹 page, read from the same config the game uses. */
@RestController
class HelpController(
    private val perkService: PerkService,
    private val rewardProperties: RewardProperties,
    private val paymentProperties: PaymentProperties,
    @Value("\${werewolf.help.facts-cache-seconds}") private val factsCacheSeconds: Long,
) {
    @GetMapping("/api/help/facts")
    fun facts(): ResponseEntity<HelpFacts> = ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(Duration.ofSeconds(factsCacheSeconds)).cachePublic())
        .body(
            HelpFacts(
                perks = perkService.priceList(),
                rewards = RewardBreakdown.catalog(rewardProperties),
                refund = HelpRefund(
                    paymentProperties.selfRefundDays,
                    paymentProperties.selfRefundWindowDays,
                    paymentProperties.selfRefundMaxPerWindow,
                ),
            ),
        )
}
