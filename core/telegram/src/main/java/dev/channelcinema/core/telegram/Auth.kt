package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

data class TdParams(
    val useTestDc: Boolean,
    val databaseDirectory: String,
    val filesDirectory: String,
    val encryptionKey: ByteArray,
    val apiId: Int,
    val apiHash: String,
    val languageCode: String,
    val deviceModel: String,
    val systemVersion: String,
    val appVersion: String,
)

data class CodeInfo(
    val phone: String,
    val delivery: String,
    val length: Int,
    val timeoutSec: Int,
    val canResend: Boolean,
    val nextDelivery: String?,
    val unsupportedDelivery: Boolean,
)

sealed interface AuthUi {
    data object Loading : AuthUi
    data class Phone(val error: String? = null) : AuthUi
    data class Qr(val link: String) : AuthUi
    data class Code(val info: CodeInfo, val error: String? = null) : AuthUi
    data class EmailAddress(val error: String? = null) : AuthUi
    data class EmailCode(val emailPattern: String, val length: Int, val error: String? = null) : AuthUi
    data class Password(val hint: String, val hasRecovery: Boolean, val recoveryEmailPattern: String, val recoveryRequested: Boolean = false, val error: String? = null) : AuthUi
    data object Registration : AuthUi
    data object PremiumPurchase : AuthUi
    data object Ready : AuthUi
    data object LoggingOut : AuthUi
    data object Closed : AuthUi
    data class Unsupported(val stateName: String) : AuthUi
}

object AuthMapper {
    fun describe(t: TdApi.AuthenticationCodeType?): String = when (t) {
        null -> "unknown"
        is TdApi.AuthenticationCodeTypeTelegramMessage -> "a message in your Telegram app"
        is TdApi.AuthenticationCodeTypeSms, is TdApi.AuthenticationCodeTypeSmsWord, is TdApi.AuthenticationCodeTypeSmsPhrase -> "an SMS"
        is TdApi.AuthenticationCodeTypeCall -> "a phone call"
        is TdApi.AuthenticationCodeTypeFlashCall -> "a flash call"
        is TdApi.AuthenticationCodeTypeMissedCall -> "a missed call"
        is TdApi.AuthenticationCodeTypeFragment -> "Fragment"
        is TdApi.AuthenticationCodeTypeFirebaseAndroid -> "device verification"
        else -> t::class.java.simpleName
    }

    fun codeLength(t: TdApi.AuthenticationCodeType?): Int = when (t) {
        is TdApi.AuthenticationCodeTypeTelegramMessage -> t.length
        is TdApi.AuthenticationCodeTypeSms -> t.length
        is TdApi.AuthenticationCodeTypeCall -> t.length
        is TdApi.AuthenticationCodeTypeMissedCall -> t.length
        is TdApi.AuthenticationCodeTypeFragment -> t.length
        is TdApi.AuthenticationCodeTypeFirebaseAndroid -> t.length
        else -> 0
    }

    fun map(state: TdApi.AuthorizationState): AuthUi = when (state) {
        is TdApi.AuthorizationStateWaitTdlibParameters -> AuthUi.Loading
        is TdApi.AuthorizationStateWaitPhoneNumber -> AuthUi.Phone()
        is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> AuthUi.Qr(state.link)
        is TdApi.AuthorizationStateWaitCode -> AuthUi.Code(codeInfo(state.codeInfo))
        is TdApi.AuthorizationStateWaitEmailAddress -> AuthUi.EmailAddress()
        is TdApi.AuthorizationStateWaitEmailCode -> AuthUi.EmailCode(state.codeInfo?.emailAddressPattern.orEmpty(), state.codeInfo?.length ?: 0)
        is TdApi.AuthorizationStateWaitPassword -> AuthUi.Password(state.passwordHint.orEmpty(), state.hasRecoveryEmailAddress, state.recoveryEmailAddressPattern.orEmpty())
        is TdApi.AuthorizationStateWaitRegistration -> AuthUi.Registration
        is TdApi.AuthorizationStateWaitPremiumPurchase -> AuthUi.PremiumPurchase
        is TdApi.AuthorizationStateReady -> AuthUi.Ready
        is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosing -> AuthUi.LoggingOut
        is TdApi.AuthorizationStateClosed -> AuthUi.Closed
        else -> AuthUi.Unsupported(state::class.java.simpleName)
    }

    fun codeInfo(i: TdApi.AuthenticationCodeInfo): CodeInfo = CodeInfo(
        phone = i.phoneNumber.orEmpty(),
        delivery = describe(i.type),
        length = codeLength(i.type),
        timeoutSec = i.timeout,
        canResend = i.nextType != null,
        nextDelivery = i.nextType?.let { describe(it) },
        unsupportedDelivery = i.type is TdApi.AuthenticationCodeTypeFirebaseAndroid,
    )

    fun errorText(e: TdException): String = when {
        e.message.contains("PHONE_NUMBER_INVALID") -> "That phone number isn't valid."
        e.message.contains("API_ID_INVALID") || e.message.contains("API_ID_PUBLISHED_FLOOD") -> "Telegram rejected the API credentials. Check api_id and api_hash."
        e.message.contains("PHONE_CODE_INVALID") -> "That code is wrong."
        e.message.contains("PHONE_CODE_EXPIRED") -> "That code has expired. Request a new one."
        e.message.contains("PASSWORD_HASH_INVALID") -> "Wrong password."
        e.message.contains("EMAIL_ADDRESS_INVALID") -> "That email address isn't valid."
        e.message.contains("CODE_INVALID") -> "That code is wrong."
        e.floodWaitSeconds != null -> "Telegram asked to wait ${e.floodWaitSeconds} s."
        else -> e.message
    }
}

/** Drives every login screen from TDLib's authorization state (§5.3). */
class AuthManager(
    private val gateway: TdGateway,
    private val params: () -> TdParams,
    private val scope: CoroutineScope,
    private val onLoggedOut: suspend () -> Unit = {},
) {
    private val _ui = MutableStateFlow<AuthUi>(AuthUi.Loading)
    val ui: StateFlow<AuthUi> = _ui

    private var userInitiatedLogout = false

    fun start() {
        scope.launch {
            gateway.authState.filterNotNull().collect { handle(it) }
        }
    }

    private suspend fun handle(state: TdApi.AuthorizationState) {
        if (state is TdApi.AuthorizationStateWaitTdlibParameters) {
            val p = params()
            runCatching {
                gateway.send(
                    TdApi.SetTdlibParameters(
                        p.useTestDc, p.databaseDirectory, p.filesDirectory, p.encryptionKey, true, true, true, false,
                        p.apiId, p.apiHash, p.languageCode, p.deviceModel, p.systemVersion, p.appVersion,
                    ),
                )
            }.onFailure { _ui.value = AuthUi.Phone(error = (it as? TdException)?.let(AuthMapper::errorText) ?: it.message) }
            return
        }
        _ui.value = AuthMapper.map(state)
        if (state is TdApi.AuthorizationStateClosed && userInitiatedLogout) {
            userInitiatedLogout = false
            onLoggedOut()
        }
    }

    private suspend fun <R : TdApi.Object> act(fn: TdApi.Function<R>, onError: (String) -> AuthUi) {
        try {
            gateway.send(fn)
        } catch (e: TdException) {
            _ui.value = onError(AuthMapper.errorText(e))
        }
    }

    suspend fun submitPhone(phone: String) = act(TdApi.SetAuthenticationPhoneNumber(phone.trim(), null)) { AuthUi.Phone(it) }

    suspend fun requestQr() = act(TdApi.RequestQrCodeAuthentication(LongArray(0))) { AuthUi.Phone(it) }

    suspend fun submitCode(code: String) {
        val cur = _ui.value as? AuthUi.Code
        act(TdApi.CheckAuthenticationCode(code.trim())) { msg -> cur?.copy(error = msg) ?: AuthUi.Phone(msg) }
    }

    suspend fun resendCode() {
        val cur = _ui.value as? AuthUi.Code
        act(TdApi.ResendAuthenticationCode(TdApi.ResendCodeReasonUserRequest())) { msg -> cur?.copy(error = msg) ?: AuthUi.Phone(msg) }
    }

    suspend fun submitEmail(email: String) = act(TdApi.SetAuthenticationEmailAddress(email.trim())) { AuthUi.EmailAddress(it) }

    suspend fun submitEmailCode(code: String) {
        val cur = _ui.value as? AuthUi.EmailCode
        act(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(code.trim()))) { msg ->
            cur?.copy(error = msg) ?: AuthUi.EmailAddress(msg)
        }
    }

    suspend fun submitPassword(password: String) {
        val cur = _ui.value as? AuthUi.Password
        act(TdApi.CheckAuthenticationPassword(password)) { msg -> cur?.copy(error = msg) ?: AuthUi.Phone(msg) }
    }

    suspend fun requestPasswordRecovery() {
        val cur = _ui.value as? AuthUi.Password ?: return
        act(TdApi.RequestAuthenticationPasswordRecovery()) { msg -> cur.copy(error = msg) }
        if (_ui.value === cur || _ui.value is AuthUi.Password) _ui.value = cur.copy(recoveryRequested = true, error = null)
    }

    /** Verifies the emailed code, then clears the cloud password so login can complete. */
    suspend fun submitRecoveryCode(code: String) {
        val cur = _ui.value as? AuthUi.Password ?: return
        try {
            gateway.send(TdApi.CheckAuthenticationPasswordRecoveryCode(code.trim()))
            gateway.send(TdApi.RecoverAuthenticationPassword(code.trim(), "", ""))
        } catch (e: TdException) {
            _ui.value = cur.copy(recoveryRequested = true, error = AuthMapper.errorText(e))
        }
    }

    suspend fun logOut() {
        userInitiatedLogout = true
        runCatching { gateway.send(TdApi.LogOut()) }
    }

    fun backToPhone() {
        _ui.value = AuthUi.Phone()
    }
}
