package com.werewolf.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Admin credit grants (AdminService). The admins are the user ids in
 * ADMIN_USER_IDS (Google/WeChat ids, never guests); the 4-digit PIN comes from
 * ADMIN_PIN. Either unset: nobody is admin / grants are refused (503), rather
 * than a default that would be public in git.
 */
@ConfigurationProperties(prefix = "werewolf.admin")
data class AdminProperties(
    val pin: String,
    val userIds: List<String>,
    val maxGrant: Int,
    val maxWrongPins: Int,
    val pinLockoutMinutes: Long,
)
