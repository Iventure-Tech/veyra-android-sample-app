package co.veyra.bank

import android.content.Context
import co.veyra.common.outcome.ResponseStatus
import co.veyra.wallet.sdk.DigitiseResult

/**
 * The `clientRequestId` of the add-token (digitise) that created each token, by the token's token
 * unique reference. A token does not carry it, so the app keeps it: "Remove token" names the add-token
 * attempt with `deactivateDigitise(clientRequestId)`, and the SDK removes the token from this phone
 * when the server says `APPROVED`.
 *
 * A token with no recorded id (added before the app kept them) is removed with
 * `deactivateToken(tokenUniqueReference)` instead.
 */
object CardRequestIds {

    private const val PREFS = "VeyraBankCardRequestIds"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Remembers the attempt's id when the digitise added a token. */
    fun record(context: Context, result: DigitiseResult) {
        val (tokenUniqueReference, clientRequestId) = cardRequestId(result) ?: return
        prefs(context).edit().putString(tokenUniqueReference, clientRequestId).apply()
    }

    /** The id of the add-token that created [tokenUniqueReference], or null when none was recorded. */
    fun get(context: Context, tokenUniqueReference: String): String? =
        prefs(context).getString(tokenUniqueReference, null)

    /** Forgets the token's id once the token is removed. */
    fun forget(context: Context, tokenUniqueReference: String) {
        prefs(context).edit().remove(tokenUniqueReference).apply()
    }
}

/**
 * The token a digitise added and the id it was sent with, or null when it added no token. `APPROVED`
 * covers both response codes: a token that still needs activating is on the phone too.
 */
fun cardRequestId(result: DigitiseResult): Pair<String, String>? {
    if (result.responseStatus != ResponseStatus.APPROVED) return null
    val tokenUniqueReference = result.tokenUniqueReference?.takeIf { it.isNotBlank() } ?: return null
    val clientRequestId = result.clientRequestId?.takeIf { it.isNotBlank() } ?: return null
    return tokenUniqueReference to clientRequestId
}
