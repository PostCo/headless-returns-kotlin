package co.postco.returns

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** A question to show the customer. [field] names the input; `bank_account` can't be taken here. */
@Serializable
public data class RequiredInput(
    val field: String,
    /** The API leaves this out for some required inputs. */
    val required: Boolean = true,
    val question: String? = null,
    val title: String? = null,
    val type: String? = null,
    val stage: Int? = null,
    val choices: List<String> = emptyList(),
    val min: Int? = null,
    val options: List<Option> = emptyList(),
)

@Serializable
public data class Option(val id: String, val name: String)

/** [question] is a [RequiredInput.question]. Send [text], or [options] holding option ids. */
@Serializable
public data class Answer(val question: String, val text: String? = null, val options: List<String>? = null) {
    override fun toString(): String = "Answer(question=$question)"
}

@Serializable
internal data class QuestionsRequest(val revision: String, val answers: List<Answer>)

@Serializable
public data class Questions(
    val status: String,
    val inputs: List<RequiredInput>,
    val nextAction: NextAction? = null,
)

@Serializable
public data class QuestionsResult(val `return`: Return, val questions: Questions) : Answered {
    override val nextAction: NextAction get() = questions.nextAction ?: `return`.nextAction
    override val asked: List<RequiredInput> get() = questions.inputs
}

@Serializable
public data class Quantity(val available: Int? = null, val selected: Int? = null)

@Serializable
public data class UnitRef(val position: Int, val ref: String)

@Serializable
public data class ReturnableLine(
    val id: String,
    val eligible: Boolean,
    val name: String,
    val productTitle: String,
    val variantTitle: String? = null,
    val imageUrl: String? = null,
    val quantity: Quantity,
    val units: List<UnitRef>,
    val returnableUntil: String? = null,
    val money: LineMoney = LineMoney(),
    /** Set when the line can't be picked. */
    val restriction: Restriction? = null,
)

@Serializable
public data class LineMoney(val unitPrice: Money? = null, val total: Money? = null, val label: String? = null)

@Serializable
public data class Restriction(val code: String? = null, val message: String? = null)

@Serializable
public data class ItemPage(
    val currency: String,
    val lines: List<ReturnableLine>,
    val page: Int,
    val total: Int,
    val nextPage: Int? = null,
)

/** Pass [reference] to [ReturnSession.removeChoice]. */
@Serializable
public data class SavedChoice(
    val reference: String,
    val type: String,
    val method: String,
    val lineItemId: String,
    val title: String,
    val replacementTitle: String? = null,
)

@Serializable
public data class ItemsResult(
    val `return`: Return,
    val items: ItemPage,
    val selected: List<Item> = emptyList(),
    val saved: List<SavedChoice> = emptyList(),
) : Answered {
    override val nextAction: NextAction get() = `return`.nextAction
}

/** [images] and [note] are `required`, `optional` or `none`. Required photos need the web return center. */
@Serializable
public data class Reason(
    val id: String,
    val name: String,
    val selected: Boolean,
    val images: String,
    val note: String,
)

@Serializable
public data class Gap(val step: String, val code: String)

@Serializable
public data class Requirements(
    val status: String,
    val nextAction: NextAction,
    val requiredInputs: List<RequiredInput>,
    val gaps: List<Gap>,
    val reasons: List<Reason>,
    val optionalInputs: List<RequiredInput> = emptyList(),
)

@Serializable
public data class Offer(
    val method: String,
    val kind: String,
    val name: String,
    val value: Money,
    val bonus: Money,
    val total: Money,
    val description: String? = null,
) {
    /** False for methods such as `online_bank_transfer`, which only the web return center can save. */
    val canSaveInApp: Boolean get() = method in SAVABLE_METHODS
}

internal val SAVABLE_METHODS: Set<String> =
    RefundMethod.entries.map { it.name.lowercase() }.toSet() + "same_product"

@Serializable
public data class Item(
    val id: String,
    val lineItemId: String,
    val requirements: Requirements,
    val offers: List<Offer> = emptyList(),
)

@Serializable
public data class ItemResult(val `return`: Return, val item: Item) : Answered {
    override val nextAction: NextAction get() = item.requirements.nextAction
    override val needsReturnCenter: Boolean get() = item.requirements.status == "hosted_continuation"
    override val asked: List<RequiredInput> get() = item.requirements.requiredInputs
}

@Serializable
internal data class SelectItemRequest(val revision: String, val unitRef: String)

@Serializable
internal data class ReasonRequest(val revision: String, val reasonId: String, val note: String? = null) {
    override fun toString(): String = "ReasonRequest"
}

@Serializable
internal data class ItemAnswersRequest(
    val revision: String,
    val stage: Int,
    val answers: List<Answer>,
    val method: String? = null,
)

public enum class RefundMethod { ORIGINAL_PAYMENT_METHOD, SHOPIFY_STORE_CREDIT, GIFT_CARD, DISCOUNT_CODE }

public sealed interface Resolution {
    public data class Refund(val method: RefundMethod) : Resolution

    /** [variantId] is a [Variant.id] from [ReturnSession.listReplacements]. */
    public data class SameProductExchange(val variantId: String) : Resolution
}

@Serializable
public data class Variant(
    val id: String,
    val price: Money,
    val bonus: Money,
    val balance: Money,
    val title: String? = null,
    val options: List<String> = emptyList(),
    val imageUrl: String? = null,
)

/** [variants] is filled only when [status] is `ready`. */
@Serializable
public data class Replacements(
    val status: String,
    val variants: List<Variant> = emptyList(),
    val code: String? = null,
    val nextAction: NextAction? = null,
    /** On `input_required`, such as stage 4 questions to send with [ReturnSession.answerItemQuestions]. */
    val requiredInputs: List<RequiredInput> = emptyList(),
    val gaps: List<Gap> = emptyList(),
)

@Serializable
public data class ReplacementsResponse(
    val `return`: Return,
    val replacements: Replacements,
    @Transient val itemId: String? = null,
) : Answered {
    override val nextAction: NextAction
        get() = replacements.nextAction ?: when {
            replacements.status != "ready" -> NextAction("reload_item", itemId = itemId)
            replacements.variants.isEmpty() -> NextAction("choose_method", itemId = itemId)
            else -> NextAction("choose_replacement", method = "same_product", itemId = itemId)
        }
    override val needsReturnCenter: Boolean get() = replacements.status == "hosted_continuation"
    override val asked: List<RequiredInput> get() = replacements.requiredInputs
}

@Serializable
internal data class SelectionRequest(val revision: String, val method: String, val variantId: String? = null)

@Serializable(with = SelectionStatusSerializer::class)
public enum class SelectionStatus { SAVED, INPUT_REQUIRED, HOSTED_CONTINUATION, UNAVAILABLE, UNKNOWN }

internal object SelectionStatusSerializer :
    WireEnum<SelectionStatus>("SelectionStatus", SelectionStatus.entries.toTypedArray(), SelectionStatus.UNKNOWN)

@Serializable
public data class Selection(
    val status: SelectionStatus,
    val nextAction: NextAction,
    val code: String? = null,
    val reference: String? = null,
    val requiredInputs: List<RequiredInput> = emptyList(),
    val gaps: List<Gap> = emptyList(),
)

@Serializable
public data class SelectionResult(val `return`: Return, val selection: Selection) : Answered {
    override val nextAction: NextAction get() = selection.nextAction
    override val needsReturnCenter: Boolean
        get() = selection.status == SelectionStatus.HOSTED_CONTINUATION
    override val asked: List<RequiredInput> get() = selection.requiredInputs
}

@Serializable
internal data class RemoveRequest(val revision: String, val reference: String)

@Serializable
public data class Removed(val type: String, val lineItemId: String)

@Serializable
public data class RemovalResult(val `return`: Return, val removed: Removed) : Answered {
    override val nextAction: NextAction get() = `return`.nextAction
}
