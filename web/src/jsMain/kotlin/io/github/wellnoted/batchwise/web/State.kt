package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Whether this browser is signed in, and as whom. */
sealed interface Session {
    data object Loading : Session
    data class SignedOut(val message: String? = null) : Session
    data class SignedIn(val me: WebMe) : Session
}

/**
 * Signing in and out. The screens only read [session] and call these; the
 * logic lives here so it can be tested without a browser.
 */
class SessionModel(private val api: BatchWiseApi, private val deviceName: String) {
    var session: Session by mutableStateOf(Session.Loading)
        private set

    /** The QR sign-in on show, if one was started. */
    var qr: LoginStarted? by mutableStateOf(null)
        private set

    var qrMessage: String? by mutableStateOf(null)
        private set

    suspend fun load() {
        session = try {
            Session.SignedIn(api.me())
        } catch (e: ApiException) {
            Session.SignedOut(if (e.status == 401) null else e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Session.SignedOut("Can't reach the BatchWise server.")
        }
    }

    /** Signs in with a typed code (or a pasted pairing link). Returns the error to show, or null. */
    suspend fun signInWithCode(code: String): String? {
        if (code.isBlank()) return "Type the code first."
        return try {
            session = Session.SignedIn(api.signInWithCode(code, deviceName))
            qr = null
            null
        } catch (e: ApiException) {
            e.message
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            "Can't reach the BatchWise server."
        }
    }

    suspend fun startQr() {
        qrMessage = null
        qr = try {
            api.startQrLogin(deviceName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            qrMessage = e.message ?: "Couldn't start a sign-in."
            null
        }
    }

    /**
     * Waits for a phone to approve the QR on show, checking every [pollMillis].
     * Returns when signed in, or when the sign-in expires or fails (then [qrMessage] says why).
     */
    suspend fun waitForPhone(pollMillis: Long = 2_000) {
        val login = qr ?: return
        while (qr?.id == login.id) {
            val status = try {
                api.pollQrLogin(login.id)
            } catch (e: ApiException) {
                if (e.status == 404) {
                    startQr()
                    if (qr != null) qrMessage = "That code expired. Here's a new one."
                } else {
                    qr = null
                    qrMessage = e.message
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "waiting" // a dropped connection; try again
            }
            if (status == "signed-in") {
                // Load first: clearing the QR takes the sign-in screen, and this coroutine with it, away.
                load()
                qr = null
                return
            }
            delay(pollMillis)
        }
    }

    private var signingOut = false

    /** Signs out and revokes this browser's token on the server. */
    suspend fun signOut() {
        signingOut = true
        try {
            api.signOut()
        } catch (_: ApiException) {
            // Already revoked elsewhere: signed out either way.
        }
        session = Session.SignedOut()
        signingOut = false
    }

    /** Any request that comes back 401 means the token was revoked (from a phone, or `token revoke`). */
    fun revoked() {
        // A screen still loading when this browser signs itself out gets a 401 too; that's not news.
        if (session is Session.SignedIn && !signingOut) session = Session.SignedOut("This browser was signed out.")
    }
}

/** One meal on the overview: its occasion's name, what it is, and who's eating it. */
data class TodayMeal(val occasion: String, val title: String, val people: List<String>, val cooked: Boolean)

data class Overview(
    val household: Household,
    val meals: List<TodayMeal>,
    val recipes: Int,
    val pendingProposals: Int,
    val warnings: List<String>,
)

/** The household overview: proof the browser reads live data. Reloads whenever the change feed moves. */
class OverviewModel(private val api: BatchWiseApi, private val tripFor: (Household) -> String? = { null }) {
    var overview: Overview? by mutableStateOf(null)
        private set

    var error: String? by mutableStateOf(null)
        private set

    /** The household on its own, as soon as it arrives: the plan screens need it before the overview is complete. */
    var household: Household? by mutableStateOf(null)
        private set

    private val titles = mutableMapOf<String, String>()

    suspend fun load(today: String) {
        try {
            val household = api.household().also { this.household = it }
            val health = api.health()
            val pending = api.head(Long.MAX_VALUE).pendingProposals
            val entries = api.plan(today, today, tripFor(household))
            overview = Overview(household, entries.map { meal(household, it) }.sortedBy { it.order }.map { it.meal }, health.recipes, pending, health.warnings)
            error = null
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            error = e.message
        }
    }

    private class Ordered(val order: Int, val meal: TodayMeal)

    private suspend fun meal(household: Household, e: PlanEntry): Ordered {
        val occasions = household.dayTemplates.flatMap { it.occasions }
        val index = occasions.indexOfFirst { it.id == e.occasionId }.let { if (it < 0) Int.MAX_VALUE else it }
        val label = occasions.firstOrNull { it.id == e.occasionId }?.label ?: e.occasionId.replaceFirstChar { it.uppercase() }
        val title = when (val s = e.source) {
            is MealSource.FromRecipe -> titles.getOrPut(s.recipeId) { runCatching { api.recipe(s.recipeId).title }.getOrDefault("A recipe") }
            is MealSource.External -> s.name
            is MealSource.Leftover -> "Leftovers"
            else -> "Skipped"
        }
        val names = e.attendees.mapNotNull { a -> household.people.firstOrNull { it.id == a.personId }?.name }
        return Ordered(index, TodayMeal(label, title, names, e.cookedOn != null))
    }
}

/**
 * Keeps a screen current with the phones and assistants: asks the server what
 * changed since [lastSeq] every [intervalMillis] while [visible], and calls
 * [onChange] when anything did.
 */
class LiveUpdates(private val api: BatchWiseApi, var lastSeq: Long, private var pending: Int = -1) {
    suspend fun run(intervalMillis: Long = 5_000, visible: () -> Boolean = { true }, onChange: suspend (SyncHead) -> Unit) {
        while (true) {
            delay(intervalMillis)
            if (!visible()) continue
            val head = try {
                api.head(lastSeq)
            } catch (e: ApiException) {
                if (e.status == 401) throw e
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                continue
            }
            if (head.lastSeq != lastSeq || head.pendingProposals != pending) {
                lastSeq = head.lastSeq
                pending = head.pendingProposals
                onChange(head)
            }
        }
    }
}

/** A name for this browser in the devices list: "Edge on Windows", "Firefox on Mac". */
fun deviceName(userAgent: String): String {
    val browser = when {
        "Edg/" in userAgent -> "Edge"
        "Firefox/" in userAgent -> "Firefox"
        "Chrome/" in userAgent -> "Chrome"
        "Safari/" in userAgent -> "Safari"
        else -> "Browser"
    }
    val os = when {
        "Windows" in userAgent -> "Windows"
        "Android" in userAgent -> "Android"
        "iPhone" in userAgent || "iPad" in userAgent -> "iOS"
        "Mac OS" in userAgent -> "Mac"
        "CrOS" in userAgent -> "ChromeOS"
        "Linux" in userAgent -> "Linux"
        else -> null
    }
    return if (os != null) "$browser on $os" else browser
}
