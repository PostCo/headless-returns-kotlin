package co.postco.returns

import java.net.URLEncoder
import kotlinx.serialization.KSerializer

/**
 * One customer's journey. Writes take the return's current `revision`; use the revision in each answer
 * for the next write. No write is ever sent twice. Run one write at a time.
 */
public class ReturnSession internal constructor(
    private val transport: Transport,
    @Volatile private var token: String,
    expiresAt: String,
) {
    @Volatile
    public var expiresAt: String = expiresAt
        private set

    /** Creates the draft or resumes it. This session switches to the new token by itself. */
    public suspend fun startReturn(localeCode: String? = null, fallbackCountryCode: String? = null): StartedReturn {
        val request = StartReturnRequest(localeCode, fallbackCountryCode)
        val body = transport.encode(StartReturnRequest.serializer(), request)
        return transport.post("/returns", body, StartReturnResponse.serializer(), token) { started, status ->
            token = started.session.checkedToken(status, write = true)
            expiresAt = started.session.expiresAt
            StartedReturn(started.`return`, created = status == 201)
        }
    }

    public suspend fun listReturns(): ReturnHistory = get("/returns", ReturnHistory.serializer())

    public suspend fun getReturn(returnId: String): ReturnStatus = get(path(returnId), ReturnStatus.serializer())

    public suspend fun getQuestions(returnId: String): QuestionsResult =
        get("${path(returnId)}/questions", QuestionsResult.serializer())

    /** An empty list is valid: it passes a step that shows no questions. */
    public suspend fun answerQuestions(returnId: String, revision: String, answers: List<Answer>): QuestionsResult =
        post(
            "${path(returnId)}/questions",
            QuestionsRequest.serializer(),
            QuestionsRequest(revision, answers),
            QuestionsResult.serializer(),
        )

    /** Five order lines a page. Pass `items.nextPage` until it is null. */
    public suspend fun listItems(returnId: String, page: Int = 1): ItemsResult =
        get("${path(returnId)}/items?page=$page", ItemsResult.serializer())

    public suspend fun selectItem(returnId: String, revision: String, unitRef: String): ItemResult =
        post(
            "${path(returnId)}/items",
            SelectItemRequest.serializer(),
            SelectItemRequest(revision, unitRef),
            ItemResult.serializer(),
        )

    public suspend fun getItem(returnId: String, itemId: String): ItemResult =
        get(path(returnId, itemId), ItemResult.serializer())

    public suspend fun chooseReason(
        returnId: String,
        itemId: String,
        revision: String,
        reasonId: String,
        note: String? = null,
    ): ItemResult = post(
        "${path(returnId, itemId)}/reason",
        ReasonRequest.serializer(),
        ReasonRequest(revision, reasonId, note),
        ItemResult.serializer(),
    )

    /** [method] is required for stage 4 and refused for other stages. */
    public suspend fun answerItemQuestions(
        returnId: String,
        itemId: String,
        revision: String,
        stage: Int,
        answers: List<Answer>,
        method: String? = null,
    ): ItemResult {
        require(answers.isNotEmpty()) { "answers must not be empty" }
        return post(
            "${path(returnId, itemId)}/answers",
            ItemAnswersRequest.serializer(),
            ItemAnswersRequest(revision, stage, answers, method),
            ItemResult.serializer(),
        )
    }

    /** Other variants of the same product. */
    public suspend fun listReplacements(returnId: String, itemId: String): ReplacementsResponse =
        get("${path(returnId, itemId)}/replacements?method=same_product", ReplacementsResponse.serializer())
            .copy(itemId = itemId)

    /** Anything but [SelectionStatus.SAVED] saved nothing. */
    public suspend fun chooseResolution(
        returnId: String,
        itemId: String,
        revision: String,
        resolution: Resolution,
    ): SelectionResult {
        val request = when (resolution) {
            is Resolution.Refund -> SelectionRequest(revision, resolution.method.name.lowercase())
            is Resolution.SameProductExchange -> {
                require(resolution.variantId.isNotBlank()) { "variantId is required" }
                SelectionRequest(revision, "same_product", resolution.variantId)
            }
        }
        return post(
            "${path(returnId, itemId)}/selection",
            SelectionRequest.serializer(),
            request,
            SelectionResult.serializer(),
        )
    }

    public suspend fun removeChoice(returnId: String, revision: String, reference: String): RemovalResult =
        post(
            "${path(returnId)}/remove",
            RemoveRequest.serializer(),
            RemoveRequest(revision, reference),
            RemovalResult.serializer(),
        )

    /** Saves the chosen items to the return and lists the shipping methods. */
    public suspend fun prepareShipping(returnId: String, revision: String): ShippingResult =
        shipping(returnId, ShippingRequest(revision))

    /** Use the `addressFingerprint` from the latest shipping answer. */
    public suspend fun correctAddress(
        returnId: String,
        revision: String,
        addressFingerprint: String,
        fromAddress: AddressCorrection,
    ): ShippingResult = shipping(returnId, ShippingRequest(revision, addressFingerprint, fromAddress))

    /** Saves the shipping choice and prices the return. */
    public suspend fun quote(returnId: String, request: QuoteRequest): QuoteResult =
        post("${path(returnId)}/quote", QuoteRequest.serializer(), request, QuoteResult.serializer())

    /** Only `SUBMITTED` and `ALREADY_SUBMITTED` mean the request exists. */
    public suspend fun submit(returnId: String, request: SubmitRequest): SubmissionResult =
        post("${path(returnId)}/submit", SubmitRequest.serializer(), request, SubmissionResult.serializer())

    public suspend fun cancel(returnId: String, revision: String): CancellationResult =
        post(
            "${path(returnId)}/cancel",
            RevisionRequest.serializer(),
            RevisionRequest(revision),
            CancellationResult.serializer(),
        )

    override fun toString(): String = "ReturnSession(expiresAt=$expiresAt)"

    private suspend fun shipping(returnId: String, request: ShippingRequest): ShippingResult =
        post("${path(returnId)}/shipping", ShippingRequest.serializer(), request, ShippingResult.serializer())

    private suspend fun <T> get(path: String, answer: KSerializer<T>): T = transport.get(path, answer, token)

    private suspend fun <B, T> post(path: String, type: KSerializer<B>, request: B, answer: KSerializer<T>): T =
        transport.post(path, transport.encode(type, request), answer, token) { decoded, _ -> decoded }

    private fun path(returnId: String): String = "/returns/${segment(returnId)}"

    private fun path(returnId: String, itemId: String): String = "${path(returnId)}/items/${segment(itemId)}"

    private fun segment(value: String): String {
        require(value.isNotBlank() && value != "." && value != "..") { "An id is required" }
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
