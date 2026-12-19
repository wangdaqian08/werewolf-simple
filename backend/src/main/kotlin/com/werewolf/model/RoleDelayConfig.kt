package com.werewolf.model

/**
 * 角色延迟配置
 * 用于控制夜阶段中每个角色的操作窗口和死亡角色模拟延迟
 */
data class RoleDelayConfig(
    /**
     * 活跃角色的操作窗口时间（毫秒）
     * 玩家在此时间内可以提交夜间行动
     */
    val actionWindowMs: Long = 30000L,

    /**
     * 死亡角色的模拟延迟时间（毫秒）
     * 当角色已死亡时，backend 会等待此时间以模拟正常操作
     * 这样可以防止玩家通过时序推断出角色死亡
     */
    val deadRoleDelayMs: Long = 25000L,

    /**
     * 睁眼音频预热时间（毫秒）
     * 播放 open_eyes 音频后，等待此时间再更新 DB 子阶段
     */
    val audioWarmupMs: Long = 1500L,

    /**
     * 闭眼音频冷却时间（毫秒）
     * 播放 close_eyes 音频后，等待此时间再继续
     */
    val audioCooldownMs: Long = 2000L,

    /**
     * 角色间隔时间（毫秒）
     * 一个角色闭眼后，到下一个角色睁眼之前的间隔
     */
    val interRoleGapMs: Long = 3000L,
) {
    companion object {
        /**
         * 狼人默认配置：30秒操作窗口，25秒死亡模拟
         */
        val WEREWOLF_DEFAULT = RoleDelayConfig(30000L, 25000L)

        /**
         * 预言家默认配置：20秒操作窗口，15秒死亡模拟
         */
        val SEER_DEFAULT = RoleDelayConfig(20000L, 15000L)

        /**
         * 女巫默认配置：25秒操作窗口，20秒死亡模拟
         */
        val WITCH_DEFAULT = RoleDelayConfig(25000L, 20000L)

        /**
         * 守卫默认配置：20秒操作窗口，15秒死亡模拟
         */
        val GUARD_DEFAULT = RoleDelayConfig(20000L, 15000L)

        /** 机械狼默认配置：同预言家 */
        val MECHANICAL_WOLF_DEFAULT = SEER_DEFAULT

        /** 通灵师默认配置：同预言家 */
        val MEDIUM_DEFAULT = SEER_DEFAULT

        /** 石像鬼默认配置：同预言家（同机械狼） */
        val GARGOYLE_DEFAULT = SEER_DEFAULT

        /** 混血儿默认配置：同预言家（单步选择，开局第一夜） */
        val MIXED_BLOOD_DEFAULT = SEER_DEFAULT

        /** 狼美人默认配置：同守卫（单步选择） */
        val WOLF_BEAUTY_DEFAULT = GUARD_DEFAULT

        /** 守墓人默认配置：15秒操作窗口，8秒死亡模拟（只有一个结果子阶段，约为预言家的一半） */
        val GRAVEKEEPER_DEFAULT = RoleDelayConfig(15000L, 8000L)

        /**
         * 获取角色的默认配置
         */
        fun getDefaultForRole(role: PlayerRole): RoleDelayConfig {
            return when (role) {
                PlayerRole.WEREWOLF -> WEREWOLF_DEFAULT
                PlayerRole.SEER -> SEER_DEFAULT
                PlayerRole.WITCH -> WITCH_DEFAULT
                PlayerRole.GUARD -> GUARD_DEFAULT
                PlayerRole.MECHANICAL_WOLF -> MECHANICAL_WOLF_DEFAULT
                PlayerRole.MEDIUM -> MEDIUM_DEFAULT
                PlayerRole.GRAVEKEEPER -> GRAVEKEEPER_DEFAULT
                PlayerRole.GARGOYLE -> GARGOYLE_DEFAULT
                PlayerRole.WOLF_BEAUTY -> WOLF_BEAUTY_DEFAULT
                PlayerRole.MIXED_BLOOD -> MIXED_BLOOD_DEFAULT
                else -> RoleDelayConfig(30000L, 25000L) // 默认值
            }
        }
    }
}

/**
 * 游戏配置
 * 包含游戏房间的所有配置信息，存储在 Room.config JSONB 字段中
 */
data class GameConfig(
    /**
     * 各角色的延迟配置
     * 键为角色类型，值为对应的延迟配置
     */
    val roleDelays: Map<PlayerRole, RoleDelayConfig> = mapOf(
        PlayerRole.WEREWOLF to RoleDelayConfig.WEREWOLF_DEFAULT,
        PlayerRole.SEER to RoleDelayConfig.SEER_DEFAULT,
        PlayerRole.WITCH to RoleDelayConfig.WITCH_DEFAULT,
        PlayerRole.GUARD to RoleDelayConfig.GUARD_DEFAULT,
        PlayerRole.MECHANICAL_WOLF to RoleDelayConfig.MECHANICAL_WOLF_DEFAULT,
        PlayerRole.MEDIUM to RoleDelayConfig.MEDIUM_DEFAULT,
        PlayerRole.GRAVEKEEPER to RoleDelayConfig.GRAVEKEEPER_DEFAULT,
        PlayerRole.GARGOYLE to RoleDelayConfig.GARGOYLE_DEFAULT,
        PlayerRole.WOLF_BEAUTY to RoleDelayConfig.WOLF_BEAUTY_DEFAULT,
        PlayerRole.MIXED_BLOOD to RoleDelayConfig.MIXED_BLOOD_DEFAULT
    ),

    /**
     * 选定的夜晚背景音乐文件名（在 /audio/bgm/ 下），未选则为 null。
     */
    val bgmTrack: String? = null,

    /**
     * Whether the witch may use her antidote to save herself when the wolves'
     * target is the witch. Default true preserves the historical behavior.
     */
    val witchSelfSaveAllowed: Boolean = true,

    /**
     * Whether players may buy and use perk cards (e.g. first-night immunity) in
     * this room. Host-controlled fairness toggle; default on.
     */
    val perksAllowed: Boolean = true,

    val noKillAllowed: Boolean = false,

    val guardSkipAllowed: Boolean = false,

    /** Sheriff speaking order; rooms saved before this setting existed read as RANDOM. */
    val sheriffSpeechOrder: SheriffSpeechOrder = SheriffSpeechOrder.RANDOM,
) {
    /**
     * 获取指定角色的延迟配置
     */
    fun getDelayForRole(role: PlayerRole): RoleDelayConfig {
        return roleDelays[role] ?: RoleDelayConfig.getDefaultForRole(role)
    }

    companion object {
        /**
         * 创建默认的游戏配置
         */
        fun createDefault(): GameConfig {
            return GameConfig()
        }
    }
}