package co.postco.returns

suspend fun refundFirstItem(
    postco: PostCoReturns,
    order: String,
    contact: String,
    customerConfirms: suspend (Quote) -> Boolean,
): NextStep {
    val web = NextStep.HostedReturnCenter(postco.returnCenterUrl)
    val found = postco.lookUpOrder(order, contact)
    if (found.conflict != null) return web
    val session = found.session

    val started = session.startReturn(localeCode = "en").`return`
    val id = started.id
    if (started.state != ReturnState.DRAFT || started.awaitingPayment) {
        return postco.nextStep(session.getReturn(id))
    }

    // Order questions come first. Show `questions.inputs`, then send what the customer answered.
    var asked = session.getQuestions(id)
    if (asked.questions.status == "blocked" || asked.questions.inputs.isNotEmpty()) return postco.nextStep(asked)
    if (asked.nextAction.kind == "answer_questions") {
        asked = session.answerQuestions(id, asked.`return`.revision, emptyList())
    }

    val listed = session.listItems(id)
    val unit = listed.items.lines.firstOrNull { it.eligible && it.units.isNotEmpty() }?.units?.first()
        ?: return postco.nextStep(listed)
    var result = session.selectItem(id, listed.`return`.revision, unit.ref)

    // Show the reasons and let the customer pick one.
    val reason = result.item.requirements.reasons.firstOrNull { it.images != "required" } ?: return web
    result = session.chooseReason(id, result.item.id, result.`return`.revision, reason.id)

    // `input_required` with `choose_method` is the usual answer here: the choice is what's still missing.
    val wants = result.item.requirements
    if (wants.status != "ready" && wants.nextAction.kind != "choose_method") return postco.nextStep(result)
    if (result.item.offers.none { it.method == "original_payment_method" }) return postco.nextStep(result)

    val selection = session.chooseResolution(
        id,
        result.item.id,
        result.`return`.revision,
        Resolution.Refund(RefundMethod.ORIGINAL_PAYMENT_METHOD),
    )
    if (selection.selection.status != SelectionStatus.SAVED) return postco.nextStep(selection)

    val shipping = session.prepareShipping(id, selection.`return`.revision)
    if (shipping.shipping.status != ShippingStatus.READY) return postco.nextStep(shipping)
    val method = shipping.shipping.methods.firstOrNull() ?: return postco.nextStep(shipping)
    // Ask for every field in method.requiredContactFields and pass them as `contact`.
    if (method.requiredContactFields.isNotEmpty()) return postco.nextStep(shipping)

    val quoted = session.quote(id, QuoteRequest(shipping.`return`.revision, method.id))
    val quote = quoted.quote.quote
    if (quoted.quote.status != QuoteStatus.READY || quote == null) return postco.nextStep(quoted)
    // Show the amounts, and the replacement address when `confirmations` names it.
    if (!customerConfirms(quote)) return postco.nextStep(quoted)

    return postco.nextStep(
        session.submit(
            id,
            SubmitRequest(
                quoted.`return`.revision,
                method.id,
                quote.fingerprint,
                confirmAddress = true.takeIf { "exchange_address" in quoted.nextAction.confirmations },
            ),
        ),
    )
}

/** Returns the next step, after saving the first replacement when there is one. */
suspend fun exchangeItem(
    postco: PostCoReturns,
    session: ReturnSession,
    returnId: String,
    itemId: String,
    revision: String,
): NextStep {
    val answer = session.listReplacements(returnId, itemId)
    // `input_required` (stage 4 questions), `not_offered` (choose another method) and an empty list stop here.
    val variant = answer.replacements.variants.firstOrNull()
    if (answer.replacements.status != "ready" || variant == null) return postco.nextStep(answer)
    return postco.nextStep(
        session.chooseResolution(returnId, itemId, revision, Resolution.SameProductExchange(variant.id)),
    )
}
