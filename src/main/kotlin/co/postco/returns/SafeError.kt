package co.postco.returns

private val WORD = Regex("[a-z][a-z0-9_]{0,63}")
private val STEP = Regex("[A-Za-z][A-Za-z_]{0,63}")
private val PARAM = Regex("[a-z_][A-Za-z0-9_.\\[\\]]{0,63}")
private val REVISION = Regex("[A-Za-z0-9]{1,64}")
private val REFERENCE = Regex("[A-Za-z0-9._=+/-]{1,1024}")
private val NUMBER = Regex("[1-9][0-9]{0,17}")
private val FINGERPRINT = Regex("[0-9a-fA-F]{32}")

internal fun String.asWord(): String? = takeIf(WORD::matches)

internal fun String.asParam(): String? = takeIf(PARAM::matches)

internal fun String.asRevision(): String? = takeIf(REVISION::matches)

/** An error can be logged, so its next action keeps only values with a known shape. */
internal fun NextAction.sanitized(): NextAction? {
    val safe = NextAction(
        kind = kind.takeIf { it in KNOWN_KINDS } ?: "unknown",
        step = step?.takeIf(STEP::matches),
        stage = stage?.takeIf { it in 1..4 },
        code = code?.asWord(),
        method = method?.asWord(),
        mode = mode?.asWord(),
        itemId = itemId?.takeIf(REFERENCE::matches),
        shippingMethodId = shippingMethodId?.takeIf(NUMBER::matches),
        quoteFingerprint = quoteFingerprint?.takeIf(FINGERPRINT::matches),
        confirmations = confirmations.filter { it == "exchange_address" },
    )
    val unusable = (safe.kind == "finish_item" && safe.itemId == null) ||
        (safe.kind == "submit_return" && safe.quoteFingerprint == null)
    return safe.takeUnless { unusable }
}
