package com.yg.comic.music.kugou

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

data class KugouDevice(
    val guid: String,
    val mid: String,
    val dfid: String,
    val dev: String,
    val webgl: String,
)

data class KugouAccount(
    val token: String = "",
    val userId: String = "",
    val vipToken: String = "",
    val vipType: Int = 0,
    val nickname: String = "",
    val vipExpiry: String = "",
    val t1: String = "",
) {
    val isLoggedIn: Boolean get() = token.isNotBlank() && userId.isNotBlank()
    val hasVipToken: Boolean get() = vipToken.isNotBlank()
    val displayName: String get() = nickname.ifBlank { if (userId.isNotBlank()) "酷狗用户 ${userId.takeLast(4)}" else "未登录" }
}

data class KugouCheckinState(
    val date: String = "",
    val running: Boolean = false,
    val listenDone: Boolean = false,
    val claimedCount: Int = 0,
    val targetCount: Int = 8,
    val finished: Boolean = false,
    val message: String = "",
    val vipExpiry: String = "",
    val updatedAt: Long = 0L,
)

/**
 * 酷狗概念版账号、设备标识与每日领取状态的唯一持久化入口。
 * WorkManager 与 UI 共享同一个进程单例，账号切换时 StateFlow 即时更新。
 */
class KugouAuthStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _account = MutableStateFlow(loadAccount())
    val account: StateFlow<KugouAccount> = _account.asStateFlow()

    private val _checkin = MutableStateFlow(loadCheckin())
    val checkin: StateFlow<KugouCheckinState> = _checkin.asStateFlow()

    @Volatile
    private var cachedDevice: KugouDevice? = null

    fun ensureDevice(): KugouDevice {
        cachedDevice?.let { return it }
        return synchronized(this) {
            cachedDevice ?: run {
                var guid = prefs.getString(KEY_GUID, null)
                var dfid = prefs.getString(KEY_DFID, null)
                var dev = prefs.getString(KEY_DEV, null)
                var webgl = prefs.getString(KEY_WEBGL, null)
                if (guid.isNullOrBlank()) {
                    guid = KugouCrypto.newGuid()
                    prefs.edit().putString(KEY_GUID, guid).apply()
                }
                if (dfid.isNullOrBlank()) {
                    dfid = KugouCrypto.randomString(24)
                    prefs.edit().putString(KEY_DFID, dfid).apply()
                }
                if (dev.isNullOrBlank()) {
                    dev = KugouCrypto.randomString(10)
                    prefs.edit().putString(KEY_DEV, dev).apply()
                }
                if (webgl.isNullOrBlank()) {
                    webgl = KugouCrypto.randomWebGlHash()
                    prefs.edit().putString(KEY_WEBGL, webgl).apply()
                }
                KugouDevice(
                    guid = guid,
                    mid = KugouCrypto.calculateMid(guid),
                    dfid = dfid,
                    dev = dev,
                    webgl = webgl,
                ).also { cachedDevice = it }
            }
        }
    }

    fun saveLogin(
        token: String,
        userId: String,
        vipToken: String = "",
        vipType: Int = 0,
        nickname: String = "",
        t1: String = "",
    ) {
        val old = _account.value
        val sameUser = old.userId == userId
        val next = old.copy(
            token = token,
            userId = userId,
            vipToken = vipToken.ifBlank { old.vipToken.takeIf { sameUser }.orEmpty() },
            vipType = if (vipType != 0) vipType else old.vipType.takeIf { sameUser } ?: 0,
            nickname = nickname.ifBlank { old.nickname.takeIf { sameUser }.orEmpty() },
            vipExpiry = old.vipExpiry.takeIf { sameUser }.orEmpty(),
            t1 = t1.ifBlank { old.t1.takeIf { sameUser }.orEmpty() },
        )
        persistAccount(next)
    }

    /** 刷新登录（/v5/login_by_token）返回的增量字段：非空/非 0 才覆盖，避免把已有凭证冲掉。 */
    fun updateLoginSession(
        token: String = "",
        t1: String = "",
        vipToken: String = "",
        vipType: Int = 0,
    ) {
        val old = _account.value
        if (!old.isLoggedIn) return
        val next = old.copy(
            token = token.ifBlank { old.token },
            t1 = t1.ifBlank { old.t1 },
            vipToken = vipToken.ifBlank { old.vipToken },
            vipType = if (vipType != 0) vipType else old.vipType,
        )
        persistAccount(next)
    }

    private fun persistAccount(next: KugouAccount) {
        prefs.edit()
            .putString(KEY_TOKEN, next.token)
            .putString(KEY_USERID, next.userId)
            .putString(KEY_VIP_TOKEN, next.vipToken)
            .putInt(KEY_VIP_TYPE, next.vipType)
            .putString(KEY_NICKNAME, next.nickname)
            .putString(KEY_VIP_EXPIRY, next.vipExpiry)
            .putString(KEY_T1, next.t1)
            .apply()
        _account.value = next
    }

    fun updateVip(expiry: String, vipType: Int = 0) {
        val old = _account.value
        val next = old.copy(
            vipExpiry = expiry.ifBlank { old.vipExpiry },
            vipType = if (vipType != 0) vipType else old.vipType,
        )
        prefs.edit()
            .putString(KEY_VIP_EXPIRY, next.vipExpiry)
            .putInt(KEY_VIP_TYPE, next.vipType)
            .apply()
        _account.value = next
    }

    fun logout() {
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_USERID)
            .remove(KEY_VIP_TOKEN)
            .remove(KEY_VIP_TYPE)
            .remove(KEY_NICKNAME)
            .remove(KEY_VIP_EXPIRY)
            .remove(KEY_T1)
            .apply()
        _account.value = KugouAccount()
        updateCheckin {
            KugouCheckinState(date = today(), message = "退出登录后不会自动领取")
        }
    }

    fun autoCheckinEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_CHECKIN, true)

    fun setAutoCheckinEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECKIN, enabled).apply()
    }

    fun todayCheckin(): KugouCheckinState {
        val state = _checkin.value
        return if (state.date == today()) state else KugouCheckinState(date = today())
    }

    fun updateCheckin(transform: (KugouCheckinState) -> KugouCheckinState): KugouCheckinState {
        val current = todayCheckin()
        val next = transform(current).copy(updatedAt = System.currentTimeMillis())
        prefs.edit()
            .putString(KEY_CHECKIN_DATE, next.date)
            .putBoolean(KEY_CHECKIN_RUNNING, next.running)
            .putBoolean(KEY_CHECKIN_LISTEN, next.listenDone)
            .putInt(KEY_CHECKIN_CLAIMED, next.claimedCount)
            .putInt(KEY_CHECKIN_TARGET, next.targetCount)
            .putBoolean(KEY_CHECKIN_FINISHED, next.finished)
            .putString(KEY_CHECKIN_MESSAGE, next.message)
            .putString(KEY_CHECKIN_VIP_EXPIRY, next.vipExpiry)
            .putLong(KEY_CHECKIN_UPDATED_AT, next.updatedAt)
            .apply()
        _checkin.value = next
        return next
    }

    private fun loadAccount(): KugouAccount = KugouAccount(
        token = prefs.getString(KEY_TOKEN, "").orEmpty(),
        userId = prefs.getString(KEY_USERID, "").orEmpty(),
        vipToken = prefs.getString(KEY_VIP_TOKEN, "").orEmpty(),
        vipType = prefs.getInt(KEY_VIP_TYPE, 0),
        nickname = prefs.getString(KEY_NICKNAME, "").orEmpty(),
        vipExpiry = prefs.getString(KEY_VIP_EXPIRY, "").orEmpty(),
        t1 = prefs.getString(KEY_T1, "").orEmpty(),
    )

    private fun loadCheckin(): KugouCheckinState = KugouCheckinState(
        date = prefs.getString(KEY_CHECKIN_DATE, "").orEmpty(),
        running = prefs.getBoolean(KEY_CHECKIN_RUNNING, false),
        listenDone = prefs.getBoolean(KEY_CHECKIN_LISTEN, false),
        claimedCount = prefs.getInt(KEY_CHECKIN_CLAIMED, 0),
        targetCount = prefs.getInt(KEY_CHECKIN_TARGET, 8),
        finished = prefs.getBoolean(KEY_CHECKIN_FINISHED, false),
        message = prefs.getString(KEY_CHECKIN_MESSAGE, "").orEmpty(),
        vipExpiry = prefs.getString(KEY_CHECKIN_VIP_EXPIRY, "").orEmpty(),
        updatedAt = prefs.getLong(KEY_CHECKIN_UPDATED_AT, 0L),
    )

    companion object {
        private const val PREFS = "kugou_concept_auth"
        private const val KEY_GUID = "guid"
        private const val KEY_DFID = "dfid"
        private const val KEY_DEV = "dev"
        private const val KEY_WEBGL = "webgl"
        private const val KEY_T1 = "t1"
        private const val KEY_TOKEN = "token"
        private const val KEY_USERID = "userid"
        private const val KEY_VIP_TOKEN = "vip_token"
        private const val KEY_VIP_TYPE = "vip_type"
        private const val KEY_NICKNAME = "nickname"
        private const val KEY_VIP_EXPIRY = "vip_expiry"
        private const val KEY_AUTO_CHECKIN = "auto_checkin"
        private const val KEY_CHECKIN_DATE = "checkin_date"
        private const val KEY_CHECKIN_RUNNING = "checkin_running"
        private const val KEY_CHECKIN_LISTEN = "checkin_listen"
        private const val KEY_CHECKIN_CLAIMED = "checkin_claimed"
        private const val KEY_CHECKIN_TARGET = "checkin_target"
        private const val KEY_CHECKIN_FINISHED = "checkin_finished"
        private const val KEY_CHECKIN_MESSAGE = "checkin_message"
        private const val KEY_CHECKIN_VIP_EXPIRY = "checkin_vip_expiry"
        private const val KEY_CHECKIN_UPDATED_AT = "checkin_updated_at"

        @Volatile
        private var INSTANCE: KugouAuthStore? = null

        fun get(context: Context): KugouAuthStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: KugouAuthStore(context.applicationContext).also { INSTANCE = it }
            }

        fun today(): String = LocalDate.now().toString()
    }
}