package co.postco.returns

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private inline fun <reified T> decode(name: String): T = wireJson.decodeFromString(fixture(name))

class NextStepTest {
    private val web = NextStep.HostedReturnCenter("https://returns.example.com")

    @Test
    fun readmeRefundSubmits() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            api.playRefund()
            val step = refundFirstItem(api.client, "1001", "customer@example.com") { true }
            assertEquals(NextStep.ViewStatus(), step)
            assertEquals("/headless/v1/returns/r_1/submit", api.sent.last().path)
            assertEquals(10, api.sent.size)
        }
    }

    @Test
    fun readmeRefundStopsWhenTheMethodIsRefusedOrNothingCanBeReturned() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            api.playRefundUpToSelection()
            api.reply(200, fixture("selection").replace("\"saved\"", "\"unavailable\"")
                .replace("\"choose_shipping_method\"", "\"choose_method\""))
            val step = refundFirstItem(api.client, "1001", "customer@example.com") { true }
            assertEquals(Step.CHOOSE_METHOD, assertIs<NextStep.InApp>(step).step)

            api.answer("lookup", 201)
            api.answer("start", 201)
            api.answer("questions")
            api.reply(200, fixture("items").replace(Regex("\"lines\":\\[.*\\],\"page\""), "\"lines\":[],\"page\""))
            val empty = refundFirstItem(api.client, "1001", "customer@example.com") { true }
            assertEquals(Step.CHOOSE_ITEMS, assertIs<NextStep.InApp>(empty).step)
        }
    }

    @Test
    fun replacementsNameTheChoiceStepNotTheUnfinishedItem() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            api.answer("lookup", 201)
            val session = api.client.lookUpOrder("1001", "customer@example.com").session
            val ready = fixture("replacements").replace("\"kind\":\"choose_items\"", "\"kind\":\"finish_item\"")
            api.reply(200, ready)
            val listed = session.listReplacements("r", "i")
            assertEquals("finish_item", listed.`return`.nextAction.kind)
            val step = assertIs<NextStep.InApp>(api.client.nextStep(listed))
            assertEquals(Step.CHOOSE_REPLACEMENT, step.step)
            assertEquals("i", step.action.itemId)

            api.reply(200, ready.replace(Regex("\"variants\":\\[.*\\]"), "\"variants\":[]"))
            val empty = exchangeItem(api.client, session, "r", "i", "rev")
            assertEquals(Step.CHOOSE_METHOD, assertIs<NextStep.InApp>(empty).step)

            val head = ready.substringBefore("\"replacements\":")
            api.reply(200, head + """"replacements":{"status":"input_required",""" +
                """"next_action":{"kind":"answer_questions","stage":4,"method":"same_product"},""" +
                """"required_inputs":[{"field":"answer","question":"q","stage":4,"title":"Why?","type":"text",""" +
                """"required":true,"options":[]}],"gaps":[]}}""")
            val questions = session.listReplacements("r", "i")
            assertEquals("q", questions.replacements.requiredInputs.single().question)
            assertEquals(Step.ANSWER_QUESTIONS, assertIs<NextStep.InApp>(api.client.nextStep(questions)).step)

            api.reply(200, head + """"replacements":{"status":"not_offered",""" +
                """"next_action":{"kind":"choose_method"}}}""")
            val refused = api.client.nextStep(session.listReplacements("r", "i"))
            assertEquals(Step.CHOOSE_METHOD, assertIs<NextStep.InApp>(refused).step)
        }
    }

    @Test
    fun onlyRequiredInputsTheAppCannotSendHandOff() = FakeApi().use<FakeApi, kotlin.Unit> { api ->
        val quoted = decode<QuoteResult>("quote")
        fun step(vararg inputs: RequiredInput) =
            api.client.nextStep(quoted.copy(quote = quoted.quote.copy(inputs = inputs.toList())))

        assertEquals(web, step(RequiredInput("passport")))
        assertEquals(web, step(wireJson.decodeFromString<RequiredInput>("""{"field":"bank_account"}""")))
        assertIs<NextStep.InApp>(step(RequiredInput("passport", required = false)))
        assertIs<NextStep.InApp>(step(RequiredInput("confirm_address")))

        val submitted = decode<SubmissionResult>("submission")
        fun submit(vararg inputs: RequiredInput) = api.client.nextStep(
            submitted.copy(submission = submitted.submission.copy(
                nextAction = NextAction("submit_return"), inputs = inputs.toList())),
        )
        assertEquals(web, submit(RequiredInput("confirm_address"), RequiredInput("bank_account")))
        assertEquals(Step.SUBMIT_RETURN, assertIs<NextStep.InApp>(submit(RequiredInput("confirm_address"))).step)
    }

    @Test
    fun replacementShippingAndAddressToConfirmAreExposed() {
        val rate = """{"name":"Ground","price":{"cents":500,"currency":"USD"}}"""
        val offered = fixture("quote").replace("\"payment\":",
            """"replacement_shipping":{"selected":$rate,"options":[$rate],""" +
                """"requires_address_confirmation":true,"address":{"address1":"1 Main St"}},"payment":""")
        val shipping = checkNotNull(wireJson.decodeFromString<QuoteResult>(offered).quote.quote?.replacementShipping)
        assertEquals("Ground", shipping.selected?.name)
        assertEquals(500, shipping.options.single().price.cents)
        assertEquals("1 Main St", shipping.address?.address1)
        assertTrue(shipping.requiresAddressConfirmation)

        val confirm = fixture("submission").replace("\"status\":\"submitted\",",
            "\"status\":\"input_required\",\"address\":{\"city\":\"Austin\"},")
        assertEquals("Austin", wireJson.decodeFromString<SubmissionResult>(confirm).submission.address?.city)
    }

    @Test
    fun aRefusedReplacementAddressIsNotQuotedAgainUnchanged() = FakeApi().use<FakeApi, kotlin.Unit> { api ->
        val quoted = decode<QuoteResult>("quote")
        val refused = quoted.copy(
            quote = quoted.quote.copy(status = QuoteStatus.BLOCKED, nextAction = NextAction("review_quote")),
        )
        assertEquals(NextStep.ChangeReplacementAddress, api.client.nextStep(refused))
        val kept = refused.copy(quote = refused.quote.copy(inputs = listOf(RequiredInput("use_return_address"))))
        assertEquals(NextStep.UseReturnAddress, api.client.nextStep(kept))
    }

    @Test
    fun aChoiceOfOnlyWebMethodsOpensTheReturnCenter() = FakeApi().use<FakeApi, kotlin.Unit> { api ->
        val item = decode<ItemResult>("item")
        fun offering(vararg methods: String): ItemResult {
            val inputs = listOf(RequiredInput("method", choices = methods.toList()))
            return item.copy(item = item.item.copy(requirements = item.item.requirements.copy(requiredInputs = inputs)))
        }

        assertEquals(web, api.client.nextStep(offering("online_bank_transfer", "on_store", "advanced")))
        assertIs<NextStep.InApp>(api.client.nextStep(offering("online_bank_transfer", "same_product")))
        val offer = item.item.offers.first()
        assertTrue(offer.canSaveInApp)
        assertEquals(false, offer.copy(method = "online_bank_transfer").canSaveInApp)
    }

    @Test
    fun aDeferredInvoiceSubmitsInTheAppAndAnOwedOneOpensTheReturnCenter() = FakeApi().use<FakeApi, kotlin.Unit> { api ->
        val later = fixture("quote").replace(Regex("\"payment\":\\{[^}]*\\}"),
            "\"payment\":{\"needed_now\":false,\"timing\":\"later\",\"action\":\"invoice_later\"}")
        val quoted = wireJson.decodeFromString<QuoteResult>(later)
        assertEquals("invoice_later", quoted.quote.quote?.payment?.action)
        assertEquals(Step.SUBMIT_RETURN, assertIs<NextStep.InApp>(api.client.nextStep(quoted)).step)

        val status = wireJson.decodeFromString<ReturnStatus>(
            fixture("status").replace("\"kind\":\"card\"", "\"kind\":\"invoice\""),
        )
        assertEquals("invoice", status.payment?.kind)
        assertEquals(web, api.client.nextStep(status))
    }

    @Test
    fun historyStatesDecodeAndUnknownOnesStaySafe() {
        val entry = """{"id":"r","submitted_at":null,"state":"payment_due","awaiting_payment":true,
            "counts":{"items":1,"refunds":1,"exchanges":0}}"""
        val history = wireJson.decodeFromString<ReturnHistory>(
            """{"returns":[$entry,${entry.replace("payment_due", "on_hold")}],"can_start_another":false}""",
        )
        assertEquals(listOf(ReturnState.PAYMENT_DUE, ReturnState.UNKNOWN), history.returns.map { it.state })
    }

    @Test
    fun readmeShowsTheTestedExample() {
        val example = File("src/test/kotlin/co/postco/returns/ReadmeExample.kt").readText()
            .substringAfter("package co.postco.returns\n\n")
        val readme = File("README.md").readText()
        val (refund, exchange) = example.split("\n/** Returns", limit = 2)
        assertTrue(refund.trim() in readme)
        assertTrue("/** Returns${exchange.trimEnd()}" in readme)
    }
}
