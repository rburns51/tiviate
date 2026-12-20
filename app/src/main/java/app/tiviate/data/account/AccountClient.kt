package app.tiviate.data.account

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/** What /v1/device/start answered: the code for the person to type or scan, and how to poll for the answer. */
data class DeviceStart(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val expiresInSec: Int,
    val intervalSec: Int,
) {
    /** "K7QM4T2P" shown as "K7QM-4T2P". */
    val displayCode: String get() = if (userCode.length == 8) userCode.substring(0, 4) + "-" + userCode.substring(4) else userCode
}

/** One answer of /v1/device/poll. */
sealed interface PollResult {
    data object Pending : PollResult
    /** HTTP 429: poll less often, at [intervalSec]. */
    data class SlowDown(val intervalSec: Int) : PollResult
    data class Approved(val token: String, val deviceId: String, val accountId: String, val email: String, val name: String) : PollResult
    data object Denied : PollResult
    data object Expired : PollResult
    /** The server didn't answer, or answered something this app doesn't understand. */
    data object Failed : PollResult
}

sealed interface AccountResult {
    data class Ok(val accountId: String, val email: String, val name: String, val deviceId: String, val deviceName: String) : AccountResult
    /** HTTP 401: the token no longer works; [wipe] says the TV was removed from the account. */
    data class Rejected(val wipe: Boolean) : AccountResult
    data object Failed : AccountResult
}

sealed interface SignOutResult {
    data object Done : SignOutResult
    /** The token was already dead: the TV is signed out either way. */
    data class Rejected(val wipe: Boolean) : SignOutResult
    data object Failed : SignOutResult
}

/**
 * The account server's /v1 calls for signing a TV in and out (docs/API.md sections 0 to 3 of the server repo). No call
 * logs a token or a code. Redirects are not followed and no cookies are kept: a device token goes to the address that
 * was typed and nowhere else.
 */
class AccountClient(shared: OkHttpClient) {
    private val http: OkHttpClient = shared.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    /** True when [base] answers like a Sedate TV server (GET /v1/info). */
    suspend fun isServer(base: String): Boolean = try {
        call(Request.Builder().url("$base/v1/info").get().build()).use { r ->
            val json = if (r.isSuccessful) JSONObject(r.body.string()) else null
            json != null && json.optInt("api", 0) >= 1 && json.optString("name").startsWith("Sedate")
        }
    } catch (e: Exception) { rethrowCancel(e); false }

    /** Starts a device sign-in, or null when the server can't be reached or answers badly. */
    suspend fun start(base: String, deviceName: String, appVersion: String): DeviceStart? = try {
        val body = JSONObject().put("device_name", deviceName).put("platform", "android-tv").put("app_version", appVersion)
        call(Request.Builder().url("$base/v1/device/start").post(body.toString().toRequestBody(JSON)).build()).use { r ->
            if (!r.isSuccessful) return null
            val j = JSONObject(r.body.string())
            val start = DeviceStart(
                deviceCode = j.getString("device_code"),
                userCode = j.getString("user_code"),
                verificationUri = j.getString("verification_uri"),
                verificationUriComplete = j.getString("verification_uri_complete"),
                expiresInSec = j.optInt("expires_in", 600).coerceAtLeast(1),
                intervalSec = j.optInt("interval", 3).coerceIn(1, 60),
            )
            // The phone is sent to this address: only a web address is taken.
            if (!isWeb(start.verificationUriComplete) || !isWeb(start.verificationUri)) null else start
        }
    } catch (e: Exception) { rethrowCancel(e); null }

    suspend fun poll(base: String, deviceCode: String): PollResult = try {
        val body = JSONObject().put("device_code", deviceCode)
        call(Request.Builder().url("$base/v1/device/poll").post(body.toString().toRequestBody(JSON)).build()).use { r ->
            val text = r.body.string()
            if (r.code == 429) return PollResult.SlowDown(runCatching { JSONObject(text).getInt("interval") }.getOrDefault(10).coerceIn(1, 120))
            if (!r.isSuccessful) return PollResult.Failed
            val j = JSONObject(text)
            when (j.getString("status")) {
                "pending" -> PollResult.Pending
                "denied" -> PollResult.Denied
                "expired" -> PollResult.Expired
                "approved" -> {
                    val a = j.getJSONObject("account")
                    val token = j.getString("token")
                    if (token.isEmpty()) PollResult.Failed
                    else PollResult.Approved(token, j.getString("device_id"), a.getString("id"), a.getString("email"), a.optString("name", ""))
                }
                else -> PollResult.Failed
            }
        }
    } catch (e: Exception) { rethrowCancel(e); PollResult.Failed }

    suspend fun account(base: String, token: String): AccountResult = try {
        call(Request.Builder().url("$base/v1/account").header("Authorization", "Bearer $token").get().build()).use { r ->
            val text = r.body.string()
            if (r.code == 401) return AccountResult.Rejected(wipe(text))
            if (!r.isSuccessful) return AccountResult.Failed
            val j = JSONObject(text)
            val a = j.getJSONObject("account")
            val d = j.getJSONObject("device")
            AccountResult.Ok(a.getString("id"), a.getString("email"), a.optString("name", ""), d.getString("id"), d.optString("name", ""))
        }
    } catch (e: Exception) { rethrowCancel(e); AccountResult.Failed }

    suspend fun signOut(base: String, token: String): SignOutResult = try {
        call(Request.Builder().url("$base/v1/device/signout").header("Authorization", "Bearer $token").post("{}".toRequestBody(JSON)).build()).use { r ->
            val text = r.body.string()
            when {
                r.code == 401 -> SignOutResult.Rejected(wipe(text))
                r.isSuccessful -> SignOutResult.Done
                else -> SignOutResult.Failed
            }
        }
    } catch (e: Exception) { rethrowCancel(e); SignOutResult.Failed }

    private fun wipe(text: String): Boolean = runCatching { JSONObject(text).optBoolean("wipe", false) }.getOrDefault(false)

    private fun isWeb(url: String) = url.startsWith("https://") || url.startsWith("http://")

    private fun rethrowCancel(e: Exception) { if (e is kotlin.coroutines.cancellation.CancellationException) throw e }

    private suspend fun call(request: Request): Response = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private companion object { val JSON = "application/json".toMediaType() }
}
