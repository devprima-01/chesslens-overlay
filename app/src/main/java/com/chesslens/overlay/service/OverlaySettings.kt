package com.chesslens.overlay.service

import android.content.Context
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.gambit.GambitBook

enum class PlayerSideMode(val shortLabel: String, val displayLabel: String) {
    AUTO("AUTO", "Auto"),
    WHITE("PUTIH", "Putih"),
    BLACK("HITAM", "Hitam");

    fun next(): PlayerSideMode = when (this) {
        AUTO -> WHITE
        WHITE -> BLACK
        BLACK -> AUTO
    }

    companion object {
        fun fromName(name: String?): PlayerSideMode =
            entries.firstOrNull { it.name == name } ?: AUTO
    }
}

enum class PlayStyleMode(val shortLabel: String, val displayLabel: String) {
    NORMAL("NORMAL", "Objektif (Stockfish)"),
    MIKHAIL_TAL("🔥 TAL", "🔥 Mikhail Tal");

    fun next(): PlayStyleMode = when (this) {
        NORMAL -> MIKHAIL_TAL
        MIKHAIL_TAL -> NORMAL
    }

    companion object {
        fun fromName(name: String?): PlayStyleMode =
            entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

object OverlaySettings {
    private const val PREFS = "chesslens_prefs"
    private const val KEY_AUTO_MODE = "auto_mode"
    private const val KEY_MOVE_TIME_MS = "move_time_ms"
    private const val KEY_TARGET_ELO = "target_elo"
    private const val KEY_PLAYER_SIDE = "player_side"
    private const val KEY_GAMBIT_ID = "gambit_id"
    private const val KEY_PLAY_STYLE = "play_style"
    private const val KEY_MINIMAL_HUD = "minimal_hud"
    private const val KEY_HUD_OPACITY = "hud_opacity"
    private const val KEY_LOCK_BOX = "lock_box"
    private const val KEY_PILL_X = "pill_x"
    private const val KEY_PILL_Y = "pill_y"

    fun isAutoMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_MODE, true)

    fun setAutoMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_MODE, enabled)
            .apply()
    }

    fun getMoveTimeMs(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MOVE_TIME_MS, 350)

    fun setMoveTimeMs(context: Context, moveTimeMs: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MOVE_TIME_MS, moveTimeMs)
            .apply()
    }

    fun getTargetElo(context: Context): Int = EloProfile.clamp(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_TARGET_ELO, EloProfile.DEFAULT_ELO)
    )

    fun setTargetElo(context: Context, elo: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_TARGET_ELO, EloProfile.clamp(elo))
            .apply()
    }

    fun getPlayerSide(context: Context): PlayerSideMode = PlayerSideMode.fromName(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PLAYER_SIDE, PlayerSideMode.AUTO.name)
    )

    fun setPlayerSide(context: Context, side: PlayerSideMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PLAYER_SIDE, side.name)
            .apply()
    }

    fun getGambitId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_GAMBIT_ID, GambitBook.NONE_ID) ?: GambitBook.NONE_ID

    fun setGambitId(context: Context, gambitId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_GAMBIT_ID, gambitId)
            .apply()
    }

    fun getPlayStyle(context: Context): PlayStyleMode = PlayStyleMode.fromName(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PLAY_STYLE, PlayStyleMode.NORMAL.name)
    )

    fun setPlayStyle(context: Context, style: PlayStyleMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PLAY_STYLE, style.name)
            .apply()
    }

    fun isMinimalHud(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MINIMAL_HUD, true)

    fun setMinimalHud(context: Context, minimal: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_MINIMAL_HUD, minimal)
            .apply()
    }

    fun getHudOpacity(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_HUD_OPACITY, 35)
            .coerceIn(15, 100)

    fun setHudOpacity(context: Context, opacityPercent: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_HUD_OPACITY, opacityPercent.coerceIn(15, 100))
            .apply()
    }

    fun isBoxLocked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LOCK_BOX, false)

    fun setBoxLocked(context: Context, locked: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LOCK_BOX, locked)
            .apply()
    }

    fun getPillX(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PILL_X, 20)

    fun getPillY(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PILL_Y, 100)

    fun setPillPosition(context: Context, x: Int, y: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PILL_X, x)
            .putInt(KEY_PILL_Y, y)
            .apply()
    }
}
