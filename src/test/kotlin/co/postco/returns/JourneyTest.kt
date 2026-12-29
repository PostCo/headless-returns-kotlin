package co.postco.returns

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class JourneyTest {
    @Test
    fun exchangeFromLookupToCancel() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            api.answer("configuration")
            assertEquals(true, api.client.configuration().available)
            api.answer("lookup", 201)
            val session = api.client.lookUpOrder("1001", "customer@example.com").session
            api.answer("start", 201)
            val started = session.startReturn(localeCode = "en")
            assertEquals(true, started.created)
            assertEquals(Step.CHOOSE_ITEMS, assertIs<NextStep.InApp>(api.client.nextStep(started)).step)
            val id = started.`return`.id
            api.answer("history")
            assertEquals(1, session.listReturns().returns.size)
            api.answer("questions")
            session.getQuestions(id)
            api.answer("questions")
            session.answerQuestions(id, "9f2c41d07a3b6e58", emptyList())
            api.answer("items")
            val unit = session.listItems(id).items.lines.single().units.single().ref
            api.answer("item", 201)
            val picked = session.selectItem(id, "9f2c41d07a3b6e58", unit)
            assertEquals(Step.CHOOSE_REASON, assertIs<NextStep.InApp>(api.client.nextStep(picked)).step)
            val item = picked.item
            api.answer("item")
            session.getItem(id, item.id)
            api.answer("item")
            session.chooseReason(id, item.id, "9f2c41d07a3b6e58", "9")
            api.answer("item")
            session.answerItemQuestions(id, item.id, "9f2c41d07a3b6e58", 1, listOf(Answer("q_1", text = "Snug")))
            api.answer("replacements")
            val variant = session.listReplacements(id, item.id).replacements.variants.single()
            api.answer("selection", 201)
            val selection = session.chooseResolution(id, item.id, "9f2c41d07a3b6e58", Resolution.SameProductExchange(variant.id))
            assertEquals(SelectionStatus.SAVED, selection.selection.status)
            api.answer("selection", 201)
            session.chooseResolution(id, item.id, "9f2c41d07a3b6e58", Resolution.Refund(RefundMethod.ORIGINAL_PAYMENT_METHOD))
            api.answer("remove")
            session.removeChoice(id, "9f2c41d07a3b6e58", "choice_1")
            api.answer("shipping")
            val method = session.prepareShipping(id, "9f2c41d07a3b6e58").shipping.methods.single()
            assertEquals(listOf("phone"), method.requiredContactFields)
            api.answer("shipping")
            session.correctAddress(
                id,
                "9f2c41d07a3b6e58",
                "b4517277775360b96b2455bc778110c9",
                AddressCorrection("1 Main St", "Austin", "78701"),
            )
            api.answer("quote")
            val quoted = session.quote(id, QuoteRequest("9f2c41d07a3b6e58", method.id, contact = Contact(phone = "+15550100200")))
            val fingerprint = quoted.quote.quote!!.fingerprint
            assertEquals(Step.SUBMIT_RETURN, assertIs<NextStep.InApp>(api.client.nextStep(quoted)).step)
            api.answer("submission")
            val submitted = session.submit(id, SubmitRequest("9f2c41d07a3b6e58", method.id, fingerprint))
            assertEquals(SubmissionStatus.SUBMITTED, submitted.submission.status)
            api.answer("status")
            assertIs<NextStep.HostedReturnCenter>(api.client.nextStep(session.getReturn(id)))
            api.answer("cancel")
            assertEquals(CancellationStatus.CANCELLED, session.cancel(id, "9f2c41d07a3b6e58").cancellation.status)

            val item1 = "/headless/v1/returns/r_1/items/i_1"
            val expected = listOf(
                "GET /headless/v1/configuration",
                "POST /headless/v1/sessions",
                "POST /headless/v1/returns",
                "GET /headless/v1/returns",
                "GET /headless/v1/returns/r_1/questions",
                "POST /headless/v1/returns/r_1/questions",
                "GET /headless/v1/returns/r_1/items?page=1",
                "POST /headless/v1/returns/r_1/items",
                "GET $item1",
                "POST $item1/reason",
                "POST $item1/answers",
                "GET $item1/replacements?method=same_product",
                "POST $item1/selection",
                "POST $item1/selection",
                "POST /headless/v1/returns/r_1/remove",
                "POST /headless/v1/returns/r_1/shipping",
                "POST /headless/v1/returns/r_1/shipping",
                "POST /headless/v1/returns/r_1/quote",
                "POST /headless/v1/returns/r_1/submit",
                "GET /headless/v1/returns/r_1",
                "POST /headless/v1/returns/r_1/cancel",
            )
            assertEquals(expected, api.sent.map { "${it.method} ${it.path}" })
            api.sent.forEach {
                assertEquals("Bearer pk_test_key", it.headers["authorization"])
                assertEquals("2027-01-01", it.headers["x-headless-version"])
                assertNull(it.headers["x-headless-buyer-ip"])
                assertEquals(if (it.method == "POST") "application/json" else null, it.headers["content-type"])
            }
            assertNull(api.sent[0].headers["x-headless-session"])
            assertNull(api.sent[1].headers["x-headless-session"])
            assertEquals("sess_1", api.sent[2].headers["x-headless-session"])
            assertEquals("sess_2", api.sent[3].headers["x-headless-session"])
            assertEquals("""{"revision":"9f2c41d07a3b6e58","shipping_method_id":"3","contact":{"phone":"+15550100200"}}""",
                api.sent[17].body)
        }
    }

    @Test
    fun secondAddressLineIsOmittedClearedOrSet() {
        fun encoded(line: SecondLine) =
            wireJson.encodeToString(AddressCorrection.serializer(), AddressCorrection("1 Main", "Austin", "1", null, line))

        assertFalse("address2" in encoded(SecondLine.Keep))
        assertFalse("province" in encoded(SecondLine.Keep))
        assertEquals(true, """"address2":null""" in encoded(SecondLine.Clear))
        assertEquals(true, """"address2":"Unit 2"""" in encoded(SecondLine.Value("Unit 2")))
    }
}
