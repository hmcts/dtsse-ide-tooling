package uk.gov.hmcts.notify.tools

import kotlinx.serialization.json.JsonElement
import uk.gov.hmcts.ide.common.array
import uk.gov.hmcts.ide.common.obj
import uk.gov.hmcts.ide.common.string
import java.text.Collator
import java.util.Collections
import java.util.Locale

data class NotifyProduct(
    val id: String,
    val label: String,
    /** An AAT Key Vault. */
    val vault: String,
    /** The secret in [vault] holding the product's Notify API key. */
    val secret: String,
    val note: String? = null,
)

private fun product(id: String, label: String, vault: String, secret: String, note: String? = null) =
    NotifyProduct(id, label, vault, secret, note)

private const val UK_GOV_NOTIFY_API_KEY = "uk-gov-notify-api-key"
private const val GOVUK_NOTIFY_API_KEY = "govuk-notify-api-key"
private const val NOTIFY_API_KEY = "notify-api-key"
private const val NO_CHART = "unverified: no chart in the workspace"

// Each entry is the secret the service mounts from its AAT vault, per its chart or HelmRelease `keyVaults:` block
// and app config. A product with more than one key gets one entry per key, as each key may belong to a different
// Notify service.
//
// Left out, and addable through mergeProducts (the plugin's products setting):
// - Civil's `live`, `guest-list` and base `gov-notify-api-key` keys.
// - Copies of keys listed here: the `*-secondary` probate keys, the per-product `notify-mca-api-key` copies,
//   `cath-bootstrap-aat` and `ethos-shared-aat`.
// - Transcribe, which has no key seeded in AAT.
val BUILT_IN_PRODUCTS: List<NotifyProduct> =
    Collections.unmodifiableList(
        listOf(
            product("adoption", "Adoption", "adoption-aat", UK_GOV_NOTIFY_API_KEY),
            product("aac", "Manage Case Assignment (NoC)", "aac-aat", "notify-mca-api-key-secret", "NoC emails for every service"),
            product("cath", "CaTH", "cath-aat", GOVUK_NOTIFY_API_KEY),
            product(
                "civil",
                "Civil",
                "civil-aat",
                "gov-notify-pretends-api-key",
                "AAT's civil-service uses this key instead of the base gov-notify-api-key",
            ),
            product("cmc", "CMC", "cmc-aat", NOTIFY_API_KEY),
            product("em-ccdorc", "EM CCD orchestrator", "em-ccdorc-aat", "notification-api-key"),
            product("em-hrs", "EM hearing recordings", "em-hrs-api-aat", "notification-api-key"),
            product("et", "ET (callbacks, SYA)", "et-aat", "gov-notify-api-key"),
            product("et-pet", "ET PET (ET1/ET3)", "et-pet-aat", GOVUK_NOTIFY_API_KEY),
            product("finrem", "FinRem", "finrem-aat", "gov-uk-notification-key"),
            product("fpl", "FPL", "fpl-aat", NOTIFY_API_KEY),
            product("ia", "IA (asylum)", "ia-aat", "ia-gov-notify-key"),
            product("ia-bail", "IA (bail)", "ia-aat", "ia-bail-gov-notify-key"),
            product("idam", "IDAM", "idam-idam-aat", NOTIFY_API_KEY),
            product("nfdiv", "NFDiv", "nfdiv-aat", UK_GOV_NOTIFY_API_KEY),
            product("payment-email", "Payments (email)", "ccpay-aat", "notifications-email-apikey"),
            product("payment-letter", "Payments (letters)", "ccpay-aat", "notifications-letter-apikey"),
            product("pcs", "PCS", "pcs-aat", "gov-notify-key"),
            product("prl", "PRL", "prl-aat", "notification-client-api-key"),
            product("probate-bo", "Probate back office", "probate-aat", "probate-bo-govNotifyApiKey", "primary rotation slot"),
            product("probate-invite", "Probate executor invites", "probate-aat", "probate-notify-invite-apikey", "primary rotation slot"),
            product("pt", "PT", "pt-kv1-aat", "gov-notify-key"),
            product("sptribs", "SPTribs", "sptribs-aat", UK_GOV_NOTIFY_API_KEY),
            product("sscs", "SSCS", "sscs-aat", "notification-key", "live key; notification-test-key is for test recipients"),
            product("div", "Divorce (legacy)", "div-aat", UK_GOV_NOTIFY_API_KEY),
            product("tax-tribunals", "Tax tribunals", "tax-tribunals-cft-aat", GOVUK_NOTIFY_API_KEY),
            product("deed-poll", "Deed poll", "deed-poll-aat", NOTIFY_API_KEY, NO_CHART),
            product("enforcement", "Enforcement", "enforcement-aat", "govnotify-test-key", NO_CHART),
            product("fis", "FIS", "fis-kv-aat", UK_GOV_NOTIFY_API_KEY, "unverified: the app reads it, but the chart doesn't mount it"),
            product("hmc", "HMC", "hmc-aat", "notify-hmc-api-key", "unverified: no chart mounts it"),
            product("hwf", "Help with Fees (staff)", "help-with-fees-aat", "hwf-staff-notify-api-key", NO_CHART),
        ),
    )

/** Ids become folder names and vault and secret names become az arguments, so all are kept to this. */
val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9-]*")

private fun fromEntry(value: JsonElement): NotifyProduct? {
    val entry = value.obj() ?: return null
    val id = entry["id"].string() ?: return null
    val vault = entry["vault"].string() ?: return null
    val secret = entry["secret"].string() ?: return null
    if (listOf(id, vault, secret).any { !SAFE_NAME.matches(it) }) return null
    val label = entry["label"].string()?.takeIf { jsTrim(it).isNotEmpty() } ?: id
    return NotifyProduct(id, label, vault, secret, entry["note"].string()?.takeIf { it.isNotEmpty() })
}

/**
 * The built-in table with the entries added, or replacing a built-in entry with the same id, sorted by label.
 * Entries that aren't usable products are dropped.
 */
fun mergeProducts(entries: JsonElement?): List<NotifyProduct> {
    val byId = LinkedHashMap(BUILT_IN_PRODUCTS.associateBy { it.id })
    for (entry in entries.array().orEmpty()) fromEntry(entry)?.let { byId[it.id] = it }
    val collator = Collator.getInstance(Locale.ENGLISH)
    return byId.values.sortedWith { a, b -> collator.compare(a.label, b.label) }
}
