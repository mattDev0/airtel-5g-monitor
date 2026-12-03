package com.airtel.monitor.core.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.airtel.monitor.core.crypto.AesGcmCipher
import com.airtel.monitor.core.crypto.AndroidKeystoreSecretProvider
import com.airtel.monitor.core.crypto.SecretCipher
import com.airtel.monitor.core.network.RouterSettings
import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.RouterOperator
import com.airtel.monitor.data.model.RouterProfile
import com.airtel.monitor.data.model.RouterProfiles
import androidx.datastore.preferences.core.MutablePreferences
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "airtel_monitor_datastore",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

enum class ThemePreference { SYSTEM, LIGHT, DARK }
enum class SpeedUnitPreference { MBPS, MBS }

data class AppPreferencesSnapshot(
    val isLoaded: Boolean = false,
    val routerHost: String = CredentialMigration.DEFAULT_HOST,
    val username: String = CredentialMigration.DEFAULT_USERNAME,
    val password: String = CredentialMigration.DEFAULT_PASSWORD,
    val pollIntervalSeconds: Float = CredentialMigration.DEFAULT_POLL_INTERVAL,
    val themeMode: ThemePreference = ThemePreference.SYSTEM,
    val speedUnit: SpeedUnitPreference = SpeedUnitPreference.MBPS,
    val maskSensitive: Boolean = true,
    val hasSavedPassword: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val backgroundMonitorEnabled: Boolean = false,
    val notifyQuotaWarning: Boolean = true,
    val notifyNewSms: Boolean = true,
    val notifyNewDevice: Boolean = false,
    val notifyUnreachable: Boolean = true,
    val ussdShortcuts: List<String> = emptyList(),
    val profiles: List<RouterProfile> = emptyList(),
    val activeProfileId: String = RouterProfiles.LEGACY_ID
) {
    val activeProfile: RouterProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId }
}

/**
 * Encrypted DataStore-backed repository for router credentials and app preferences.
 * Migrates plaintext credentials from legacy SharedPreferences on first launch and deletes the old values.
 */
class AppPreferencesRepository(
    context: Context,
    private val cipher: SecretCipher = AesGcmCipher { AndroidKeystoreSecretProvider.getOrCreateKey() }
) : RouterSettings {

    private val appContext = context.applicationContext
    private val dataStore = appContext.appDataStore
    private val legacyPrefs: SharedPreferences =
        appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initMutex = Mutex()
    private val writeMutex = Mutex()
    @Volatile
    private var initialized = false

    private val _preferences = MutableStateFlow(AppPreferencesSnapshot())
    val preferencesFlow: StateFlow<AppPreferencesSnapshot> = _preferences.asStateFlow()

    init {
        scope.launch {
            ensureInitialized()
        }
    }

    suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            val current = dataStore.data.first()
            val alreadyMigrated = current[KEY_MIGRATED] == true

            val legacySource = object : LegacyPreferencesSource {
                override fun hasLegacyData(): Boolean =
                    legacyPrefs.contains(LEGACY_HOST) ||
                        legacyPrefs.contains(LEGACY_USERNAME) ||
                        legacyPrefs.contains(LEGACY_PASSWORD) ||
                        legacyPrefs.contains(LEGACY_POLL_INTERVAL)

                override fun readLegacy(): LegacyPreferencesSnapshot = LegacyPreferencesSnapshot(
                    routerHost = legacyPrefs.getString(LEGACY_HOST, null),
                    username = legacyPrefs.getString(LEGACY_USERNAME, null),
                    password = legacyPrefs.getString(LEGACY_PASSWORD, null),
                    pollIntervalSeconds = if (legacyPrefs.contains(LEGACY_POLL_INTERVAL)) {
                        legacyPrefs.getFloat(LEGACY_POLL_INTERVAL, CredentialMigration.DEFAULT_POLL_INTERVAL)
                    } else null
                )

                override fun deleteLegacyCredentials() {
                    legacyPrefs.edit()
                        .remove(LEGACY_PASSWORD)
                        .remove(LEGACY_HOST)
                        .remove(LEGACY_USERNAME)
                        .remove(LEGACY_POLL_INTERVAL)
                        .apply()
                }
            }

            runCatching {
                CredentialMigration.migrateIfNeeded(
                    alreadyMigrated = alreadyMigrated,
                    legacySource = legacySource,
                    cipher = cipher
                ) { migrated ->
                    dataStore.edit { prefs ->
                        if (migrated != null) {
                            prefs[KEY_ROUTER_HOST] = migrated.routerHost
                            prefs[KEY_USERNAME] = migrated.username
                            prefs[KEY_ENCRYPTED_PASSWORD] = migrated.encryptedPassword
                            prefs[KEY_HAS_SAVED_PASSWORD] = true
                            prefs[KEY_POLL_INTERVAL] = migrated.pollIntervalSeconds
                            if (prefs[KEY_ONBOARDING_COMPLETED] == null) {
                                prefs[KEY_ONBOARDING_COMPLETED] = true
                            }
                        }
                        prefs[KEY_MIGRATED] = true
                    }
                }
            }

            // Upgrading v3 users who already migrated credentials before KEY_ONBOARDING_COMPLETED existed
            // should not be forced back through the first-run wizard.
            val postMigrate = runCatching { dataStore.data.first() }.getOrElse { emptyPreferences() }
            if (postMigrate[KEY_MIGRATED] == true &&
                postMigrate[KEY_ONBOARDING_COMPLETED] == null &&
                postMigrate[KEY_HAS_SAVED_PASSWORD] == true
            ) {
                runCatching {
                    dataStore.edit { prefs ->
                        prefs[KEY_ONBOARDING_COMPLETED] = true
                    }
                }
            }

            val updated = runCatching { dataStore.data.first() }.getOrElse { emptyPreferences() }
            _preferences.value = decodeSnapshot(updated)
            initialized = true
        }
    }

    private fun ensureLoadedBlocking() {
        if (!initialized) {
            runBlocking(Dispatchers.IO) { ensureInitialized() }
        }
    }

    private fun decodeSnapshot(prefs: Preferences): AppPreferencesSnapshot {
        val host = prefs[KEY_ROUTER_HOST]?.trim().orEmpty().ifEmpty { CredentialMigration.DEFAULT_HOST }
        val user = prefs[KEY_USERNAME]?.trim().orEmpty().ifEmpty { CredentialMigration.DEFAULT_USERNAME }
        var savedPassword = prefs[KEY_HAS_SAVED_PASSWORD] == true
        var onboarded = prefs[KEY_ONBOARDING_COMPLETED] ?: false
        val password = if (savedPassword) {
            val enc = prefs[KEY_ENCRYPTED_PASSWORD].orEmpty()
            val decrypted = runCatching { cipher.decrypt(enc) }.getOrNull()
            if (decrypted == null) {
                savedPassword = false
                onboarded = false
                ""
            } else {
                decrypted
            }
        } else {
            CredentialMigration.DEFAULT_PASSWORD
        }
        val interval = (prefs[KEY_POLL_INTERVAL] ?: CredentialMigration.DEFAULT_POLL_INTERVAL).coerceIn(0.5f, 10.0f)
        val theme = prefs[KEY_THEME_MODE]?.let { runCatching { ThemePreference.valueOf(it) }.getOrNull() }
            ?: ThemePreference.SYSTEM
        val unit = prefs[KEY_SPEED_UNIT]?.let { runCatching { SpeedUnitPreference.valueOf(it) }.getOrNull() }
            ?: SpeedUnitPreference.MBPS
        val mask = prefs[KEY_MASK_SENSITIVE] ?: true
        val bgMonitor = prefs[KEY_BG_MONITOR_ENABLED] ?: false
        val notifyQuota = prefs[KEY_NOTIFY_QUOTA] ?: true
        val notifySms = prefs[KEY_NOTIFY_SMS] ?: true
        val notifyDevice = prefs[KEY_NOTIFY_DEVICE] ?: false
        val notifyUnreachable = prefs[KEY_NOTIFY_UNREACHABLE] ?: true
        val shortcutsRaw = prefs[KEY_USSD_SHORTCUTS].orEmpty()
        val shortcuts = shortcutsRaw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val (profiles, activeId) = profilesFrom(prefs)

        return AppPreferencesSnapshot(
            isLoaded = true,
            routerHost = host,
            username = user,
            password = password,
            pollIntervalSeconds = interval,
            themeMode = theme,
            speedUnit = unit,
            maskSensitive = mask,
            hasSavedPassword = savedPassword,
            onboardingCompleted = onboarded,
            backgroundMonitorEnabled = bgMonitor,
            notifyQuotaWarning = notifyQuota,
            notifyNewSms = notifySms,
            notifyNewDevice = notifyDevice,
            notifyUnreachable = notifyUnreachable,
            ussdShortcuts = shortcuts,
            profiles = profiles,
            activeProfileId = activeId
        )
    }

    /**
     * Profile list plus active id. Before profiles existed there was one router in the flat
     * host/user/password keys; that becomes the [RouterProfiles.LEGACY_ID] profile. The flat keys stay
     * the active profile's copy, so they always win for the active entry.
     */
    private fun profilesFrom(prefs: Preferences): Pair<List<RouterProfile>, String> {
        val mirrorHost = prefs[KEY_ROUTER_HOST]?.trim().orEmpty().ifEmpty { CredentialMigration.DEFAULT_HOST }
        val mirrorUser = prefs[KEY_USERNAME]?.trim().orEmpty().ifEmpty { CredentialMigration.DEFAULT_USERNAME }
        val mirrorEnc = prefs[KEY_ENCRYPTED_PASSWORD].orEmpty()
        val mirrorHasPass = prefs[KEY_HAS_SAVED_PASSWORD] == true
        val stored = RouterProfiles.decode(prefs[KEY_PROFILES])
        val list = stored.ifEmpty {
            listOf(
                RouterProfile(
                    id = RouterProfiles.LEGACY_ID,
                    operator = if (mirrorHost == CredentialMigration.DEFAULT_HOST) RouterOperator.AIRTEL else RouterOperator.UNKNOWN,
                    host = mirrorHost,
                    username = mirrorUser,
                    encryptedPassword = mirrorEnc,
                    hasPassword = mirrorHasPass
                )
            )
        }
        val activeId = prefs[KEY_ACTIVE_PROFILE]?.takeIf { id -> list.any { it.id == id } } ?: list.first().id
        val synced = list.map { p ->
            if (p.id != activeId) p
            else p.copy(host = mirrorHost, username = mirrorUser, encryptedPassword = mirrorEnc, hasPassword = mirrorHasPass)
        }
        return synced to activeId
    }

    /** Copies [profile]'s login into the flat keys and makes it active. */
    private fun MutablePreferences.activate(profile: RouterProfile, profiles: List<RouterProfile>) {
        this[KEY_ROUTER_HOST] = profile.host
        this[KEY_USERNAME] = profile.username
        if (profile.hasPassword && profile.encryptedPassword.isNotEmpty()) {
            this[KEY_ENCRYPTED_PASSWORD] = profile.encryptedPassword
            this[KEY_HAS_SAVED_PASSWORD] = true
        } else {
            remove(KEY_ENCRYPTED_PASSWORD)
            this[KEY_HAS_SAVED_PASSWORD] = false
        }
        this[KEY_ACTIVE_PROFILE] = profile.id
        this[KEY_PROFILES] = RouterProfiles.encode(profiles)
    }

    private suspend fun editProfiles(block: MutablePreferences.() -> Unit): AppPreferencesSnapshot {
        writeMutex.withLock {
            ensureInitialized()
            val edited = dataStore.edit { prefs ->
                prefs.block()
                prefs[KEY_MIGRATED] = true
            }
            val snapshot = decodeSnapshot(edited)
            _preferences.value = snapshot
            return snapshot
        }
    }

    /**
     * Saves a login from onboarding: updates the profile with the same host (or the unused first one),
     * otherwise adds a new router. The saved profile becomes active. Returns the new snapshot.
     */
    suspend fun saveRouterLogin(
        host: String,
        user: String,
        pass: String,
        onboardingCompleted: Boolean,
        model: RouterModel = RouterModel.UNKNOWN
    ): AppPreferencesSnapshot {
        val cleanHost = host.trim().ifEmpty { CredentialMigration.DEFAULT_HOST }
        val cleanUser = user.trim().ifEmpty { CredentialMigration.DEFAULT_USERNAME }
        val enc = cipher.encrypt(pass)
        return editProfiles {
            val (profiles, activeId) = profilesFrom(this)
            val activeIsSetUp = this[KEY_HAS_SAVED_PASSWORD] == true && this[KEY_ONBOARDING_COMPLETED] == true
            val (updated, targetId) = RouterProfiles.upsertLogin(
                profiles = profiles,
                activeId = activeId,
                activeIsSetUp = activeIsSetUp,
                host = cleanHost,
                username = cleanUser,
                encryptedPassword = enc,
                newId = { UUID.randomUUID().toString().take(8) },
                model = model
            )
            activate(updated.first { it.id == targetId }, updated)
            this[KEY_ONBOARDING_COMPLETED] = onboardingCompleted
        }
    }

    /** Makes [id] the active router. No-op (returns null) if it is unknown or already active. */
    suspend fun setActiveProfile(id: String): AppPreferencesSnapshot? {
        val current = _preferences.value
        if (current.activeProfileId == id || current.profiles.none { it.id == id }) return null
        return editProfiles {
            val (profiles, _) = profilesFrom(this)
            val target = profiles.firstOrNull { it.id == id } ?: return@editProfiles
            activate(target, profiles)
        }
    }

    /** Stores what `cmd 80` reported for a profile. Only writes when something changed. */
    suspend fun updateProfileDetection(id: String, operator: RouterOperator, model: RouterModel) {
        val existing = _preferences.value.profiles.firstOrNull { it.id == id } ?: return
        val nextOperator = if (operator == RouterOperator.UNKNOWN) existing.operator else operator
        // A known model is never relabelled as another: two routers can share an IP, and a reading taken
        // while the phone was briefly on the other one must not corrupt this profile.
        val nextModel = if (model == RouterModel.UNKNOWN || existing.model != RouterModel.UNKNOWN) existing.model else model
        if (nextOperator == existing.operator && nextModel == existing.model) return
        editProfiles {
            val (profiles, _) = profilesFrom(this)
            val updated = profiles.map { if (it.id == id) it.copy(operator = nextOperator, model = nextModel) else it }
            this[KEY_PROFILES] = RouterProfiles.encode(updated)
        }
    }

    /** Removes a router. The last remaining router can't be removed; removing the active one activates another. */
    suspend fun deleteProfile(id: String): AppPreferencesSnapshot? {
        val current = _preferences.value
        if (current.profiles.size <= 1 || current.profiles.none { it.id == id }) return null
        return editProfiles {
            val (profiles, activeId) = profilesFrom(this)
            val remaining = profiles.filterNot { it.id == id }
            if (remaining.isEmpty()) return@editProfiles
            if (activeId == id) {
                activate(remaining.first(), remaining)
            } else {
                this[KEY_PROFILES] = RouterProfiles.encode(remaining)
            }
        }
    }

    override var routerHost: String
        get() {
            ensureLoadedBlocking()
            return _preferences.value.routerHost
        }
        set(value) {
            val clean = value.trim().ifEmpty { CredentialMigration.DEFAULT_HOST }
            updateSettings(host = clean)
        }

    override var username: String
        get() {
            ensureLoadedBlocking()
            return _preferences.value.username
        }
        set(value) {
            val clean = value.trim().ifEmpty { CredentialMigration.DEFAULT_USERNAME }
            updateSettings(user = clean)
        }

    override var password: String
        get() {
            ensureLoadedBlocking()
            return _preferences.value.password
        }
        set(value) {
            updateSettings(pass = value)
        }

    var pollIntervalSeconds: Float
        get() {
            ensureLoadedBlocking()
            return _preferences.value.pollIntervalSeconds
        }
        set(value) {
            updateSettings(interval = value.coerceIn(0.5f, 10.0f))
        }

    fun updateSettings(
        host: String? = null,
        user: String? = null,
        pass: String? = null,
        interval: Float? = null,
        themeMode: ThemePreference? = null,
        speedUnit: SpeedUnitPreference? = null,
        maskSensitive: Boolean? = null,
        onboardingCompleted: Boolean? = null,
        backgroundMonitorEnabled: Boolean? = null,
        notifyQuotaWarning: Boolean? = null,
        notifyNewSms: Boolean? = null,
        notifyNewDevice: Boolean? = null,
        notifyUnreachable: Boolean? = null,
        ussdShortcuts: List<String>? = null
    ) {
        val cleanHost = host?.trim()?.ifEmpty { CredentialMigration.DEFAULT_HOST }
        val cleanUser = user?.trim()?.ifEmpty { CredentialMigration.DEFAULT_USERNAME }
        val cleanInterval = interval?.coerceIn(0.5f, 10.0f)
        val cleanShortcuts = ussdShortcuts
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()

        _preferences.update { current ->
            current.copy(
                routerHost = cleanHost ?: current.routerHost,
                username = cleanUser ?: current.username,
                password = pass ?: current.password,
                pollIntervalSeconds = cleanInterval ?: current.pollIntervalSeconds,
                themeMode = themeMode ?: current.themeMode,
                speedUnit = speedUnit ?: current.speedUnit,
                maskSensitive = maskSensitive ?: current.maskSensitive,
                hasSavedPassword = current.hasSavedPassword || pass != null,
                onboardingCompleted = onboardingCompleted ?: current.onboardingCompleted,
                backgroundMonitorEnabled = backgroundMonitorEnabled ?: current.backgroundMonitorEnabled,
                notifyQuotaWarning = notifyQuotaWarning ?: current.notifyQuotaWarning,
                notifyNewSms = notifyNewSms ?: current.notifyNewSms,
                notifyNewDevice = notifyNewDevice ?: current.notifyNewDevice,
                notifyUnreachable = notifyUnreachable ?: current.notifyUnreachable,
                ussdShortcuts = cleanShortcuts ?: current.ussdShortcuts
            )
        }

        scope.launch {
            writeMutex.withLock {
                ensureInitialized()
                val enc = if (pass != null) runCatching { cipher.encrypt(pass) }.getOrNull() else null
                val edited = runCatching {
                    dataStore.edit { prefs ->
                        if (cleanHost != null) prefs[KEY_ROUTER_HOST] = cleanHost
                        if (cleanUser != null) prefs[KEY_USERNAME] = cleanUser
                        if (enc != null) {
                            prefs[KEY_ENCRYPTED_PASSWORD] = enc
                            prefs[KEY_HAS_SAVED_PASSWORD] = true
                        }
                        if (cleanInterval != null) prefs[KEY_POLL_INTERVAL] = cleanInterval
                        if (themeMode != null) prefs[KEY_THEME_MODE] = themeMode.name
                        if (speedUnit != null) prefs[KEY_SPEED_UNIT] = speedUnit.name
                        if (maskSensitive != null) prefs[KEY_MASK_SENSITIVE] = maskSensitive
                        if (onboardingCompleted != null) prefs[KEY_ONBOARDING_COMPLETED] = onboardingCompleted
                        if (backgroundMonitorEnabled != null) prefs[KEY_BG_MONITOR_ENABLED] = backgroundMonitorEnabled
                        if (notifyQuotaWarning != null) prefs[KEY_NOTIFY_QUOTA] = notifyQuotaWarning
                        if (notifyNewSms != null) prefs[KEY_NOTIFY_SMS] = notifyNewSms
                        if (notifyNewDevice != null) prefs[KEY_NOTIFY_DEVICE] = notifyNewDevice
                        if (notifyUnreachable != null) prefs[KEY_NOTIFY_UNREACHABLE] = notifyUnreachable
                        if (cleanShortcuts != null) {
                            prefs[KEY_USSD_SHORTCUTS] = cleanShortcuts.joinToString("\n")
                        }
                        prefs[KEY_MIGRATED] = true
                    }
                }.getOrNull()
                if (edited != null) {
                    _preferences.value = decodeSnapshot(edited)
                }
            }
        }
    }

    companion object {
        const val LEGACY_PREFS_NAME = "airtel_monitor_prefs"
        private const val LEGACY_HOST = "router_host"
        private const val LEGACY_USERNAME = "router_username"
        private const val LEGACY_PASSWORD = "router_password"
        private const val LEGACY_POLL_INTERVAL = "poll_interval_seconds"

        private val KEY_ROUTER_HOST = stringPreferencesKey("router_host")
        private val KEY_USERNAME = stringPreferencesKey("router_username")
        private val KEY_ENCRYPTED_PASSWORD = stringPreferencesKey("encrypted_password")
        private val KEY_HAS_SAVED_PASSWORD = booleanPreferencesKey("has_saved_password")
        private val KEY_POLL_INTERVAL = floatPreferencesKey("poll_interval_seconds")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_SPEED_UNIT = stringPreferencesKey("speed_unit")
        private val KEY_MASK_SENSITIVE = booleanPreferencesKey("mask_sensitive")
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_BG_MONITOR_ENABLED = booleanPreferencesKey("bg_monitor_enabled")
        private val KEY_NOTIFY_QUOTA = booleanPreferencesKey("notify_quota_warning")
        private val KEY_NOTIFY_SMS = booleanPreferencesKey("notify_new_sms")
        private val KEY_NOTIFY_DEVICE = booleanPreferencesKey("notify_new_device")
        private val KEY_NOTIFY_UNREACHABLE = booleanPreferencesKey("notify_unreachable")
        private val KEY_USSD_SHORTCUTS = stringPreferencesKey("ussd_shortcuts")
        private val KEY_MIGRATED = booleanPreferencesKey("migrated_from_legacy_prefs")
        private val KEY_PROFILES = stringPreferencesKey("router_profiles")
        private val KEY_ACTIVE_PROFILE = stringPreferencesKey("active_router_profile")
    }
}
