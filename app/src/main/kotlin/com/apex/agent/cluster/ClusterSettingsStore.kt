package com.apex.agent.cluster

import android.content.Context

/**
 * Agent 集群设置（SharedPreferences 持久化，语义见 docs/agent-cluster.md）。
 *
 * 键表（不出现思考档位类键）：
 * - cluster_max_slots：槽位上限（1..8，默认 4）
 * - cluster_default_backend：默认执行后端（native / proot，默认 native）
 * - cluster_pin_limit：置顶标签上限（1..6，默认 6）
 * - cluster_ticker_speed：ticker 速度（1..10，默认 1）
 * - cluster_replay_level：回放级别（structure / parameters，默认 structure）
 */
class ClusterSettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun maxSlots(): Int = prefs.getInt(KEY_MAX_SLOTS, DEFAULT_MAX_SLOTS).coerceIn(1, 8)

    fun setMaxSlots(value: Int) {
        prefs.edit().putInt(KEY_MAX_SLOTS, value.coerceIn(1, 8)).apply()
    }

    fun defaultBackend(): String = prefs.getString(KEY_BACKEND, DEFAULT_BACKEND) ?: DEFAULT_BACKEND

    fun setDefaultBackend(value: String) {
        val allowed = if (value == "proot") "proot" else "native"
        prefs.edit().putString(KEY_BACKEND, allowed).apply()
    }

    fun pinLimit(): Int = prefs.getInt(KEY_PIN_LIMIT, DEFAULT_PIN_LIMIT).coerceIn(1, 6)

    fun setPinLimit(value: Int) {
        prefs.edit().putInt(KEY_PIN_LIMIT, value.coerceIn(1, 6)).apply()
    }

    fun tickerSpeed(): Int = prefs.getInt(KEY_TICKER_SPEED, 1).coerceIn(1, 10)

    fun setTickerSpeed(value: Int) {
        prefs.edit().putInt(KEY_TICKER_SPEED, value.coerceIn(1, 10)).apply()
    }

    /** 回放级别：structure（脱敏）/ parameters */
    fun replayLevel(): String = prefs.getString(KEY_REPLAY_LEVEL, "structure") ?: "structure"

    fun setReplayLevel(value: String) {
        val allowed = if (value == "parameters") "parameters" else "structure"
        prefs.edit().putString(KEY_REPLAY_LEVEL, allowed).apply()
    }

    companion object {
        private const val PREFS_NAME = "cluster_settings"
        private const val KEY_MAX_SLOTS = "cluster_max_slots"
        private const val KEY_BACKEND = "cluster_default_backend"
        private const val KEY_PIN_LIMIT = "cluster_pin_limit"
        private const val KEY_TICKER_SPEED = "cluster_ticker_speed"
        private const val KEY_REPLAY_LEVEL = "cluster_replay_level"
        private const val DEFAULT_MAX_SLOTS = 4
        private const val DEFAULT_BACKEND = "native"
        private const val DEFAULT_PIN_LIMIT = 6
    }
}
