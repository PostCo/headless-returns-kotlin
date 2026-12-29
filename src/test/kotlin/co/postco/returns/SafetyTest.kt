package co.postco.returns

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SECRET_TEXT = "customer@example.com"

class SafetyTest {
    private suspend fun FakeApi.session(using: PostCoReturns = client): ReturnSession {
        answer("lookup", 201)
        return using.lookUpOrder("1001", SECRET_TEXT).session
    }

    private fun error(code: String, extra: String = "") =
        """{"error":{"type":"state_error","code":"$code","message":"$SECRET_TEXT"$extra}}"""

    @Test
    fun refusalsKeepCodesAndDropFreeText() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            val cases = listOf(401 to "invalid_session", 401 to "invalid_credential", 403 to "operation_not_allowed",
                403 to "connection_not_verified", 404 to "order_not_verified", 409 to "verification_required",
                429 to "rate_limited", 503 to "temporarily_unavailable", 408 to "request_timeout",
                499 to "client_closed", 400 to "version_required", 400 to "version_not_supported")
            for ((status, code) in cases) {
                for (write in listOf(false, true)) {
                    api.reply(status, error(code), mapOf("Retry-After" to "60", "X-Request-Id" to "req-1"))
                    val thrown = assertFailsWith<PostCoReturnsException> {
                        if (write) session.cancel("r_1", "9f2c41d07a3b6e58") else session.getReturn("r_1")
                    }
                    assertEquals(code, thrown.code, "$status write=$write")
                    assertEquals(status, thrown.status)
                    assertEquals(60, thrown.retryAfterSeconds)
                    assertEquals("req-1", thrown.requestId)
                    assertEquals(write && (status >= 500 || status == 408 || status == 499), thrown.writeMayHaveHappened)
                    assertFalse(SECRET_TEXT in thrown.stackTraceToString())
                    assertNull(thrown.cause)
                    val step = api.client.nextStep(thrown)
                    if (status == 403 || code == "invalid_credential" || code.startsWith("version_")) {
                        assertIs<NextStep.HostedReturnCenter>(step, code)
                    }
                    if (code == "invalid_session") assertEquals(NextStep.LookUpAgain, step)
                }
            }
            assertEquals(1 + cases.size * 2, api.sent.size)
        }
    }

    @Test
    fun staleRevisionCarriesOnlyRetryContext() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            val current = fixture("remove").removePrefix("""{"return":""").substringBefore(""","removed":""")
            api.reply(409, error("stale_revision", ""","next_action":{"kind":"reload_return"},"return":$current"""))
            val thrown = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "old") }
            assertEquals("9f2c41d07a3b6e58", thrown.currentRevision)
            assertEquals(ReturnState.DRAFT, thrown.currentState)
            assertEquals(Step.RELOAD_RETURN, assertIs<NextStep.InApp>(api.client.nextStep(thrown)).step)
        }
    }

    @Test
    fun redirectsAreNotFollowed() = runBlocking<kotlin.Unit> {
        FakeApi().use { target ->
            FakeApi().use { api ->
                val session = api.session()
                for (status in listOf(302, 307)) {
                    api.reply(status, "", mapOf("Location" to "${target.url}/stolen"))
                    val thrown = assertFailsWith<PostCoReturnsException> { session.getReturn("r_1") }
                    assertEquals("unexpected_redirect", thrown.code)
                    api.reply(status, "", mapOf("Location" to "${target.url}/stolen"))
                    assertTrue(assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "9f2c41d07a3b6e58") }
                        .writeMayHaveHappened)
                }
                assertTrue(target.sent.isEmpty())
            }
        }
    }

    @Test
    fun malformedAnswersFailWithoutEchoingThem() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            for (body in listOf("", "<html>$SECRET_TEXT", """{"return":{"id":"$SECRET_TEXT"}}""", "null", "[]",
                "x".repeat(1_100_000))) {
                api.reply(200, body)
                val thrown = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "9f2c41d07a3b6e58") }
                assertEquals("bad_response", thrown.code)
                assertTrue(thrown.writeMayHaveHappened)
                assertNull(thrown.cause)
                assertFalse(SECRET_TEXT in thrown.stackTraceToString())
            }
            api.reply(201, """{"session":{"token":"a\r\nb","expires_at":"x"},"order":{"name":"#1"}}""")
            assertEquals("bad_response",
                assertFailsWith<PostCoReturnsException> { api.client.lookUpOrder("1", "a@b.c") }.code)
            api.reply(502, "<html>bad gateway</html>")
            assertEquals("unknown", assertFailsWith<PostCoReturnsException> { session.getReturn("r_1") }.code)
        }
    }

    @Test
    fun unknownWordsFallBackSafely() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            api.reply(200, fixture("submission").replace("\"submitted\"", "\"teleported\"")
                .replace("\"pending_review\"", "\"on_hold\"").replace("\"view_status\"}}", "\"sing\"}}"))
            val result = session.submit("r_1", SubmitRequest("9f2c41d07a3b6e58", "3", "f"))
            assertEquals(SubmissionStatus.UNKNOWN, result.submission.status)
            assertEquals(ReturnState.UNKNOWN, result.`return`.state)
            assertEquals(NextStep.ViewStatus("https://returns.example.com"), api.client.nextStep(result))
        }
    }

    @Test
    fun cardBankAndOtherWebOnlyStepsOpenTheReturnCenter() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            val web = NextStep.HostedReturnCenter("https://returns.example.com")
            api.reply(200, fixture("quote").replace("\"ready\"", "\"payment_required\""))
            assertEquals(web, api.client.nextStep(session.quote("r_1", QuoteRequest("9f2c41d07a3b6e58", "3"))))
            api.reply(200, fixture("quote").replace("\"payment_needed\":false",
                "\"inputs\":[{\"field\":\"bank_account\"}]"))
            assertEquals(web, api.client.nextStep(session.quote("r_1", QuoteRequest("9f2c41d07a3b6e58", "3"))))
            for (kind in listOf("continue_in_hosted_portal", "setup_card", "finish_payment", "pay_balance",
                "open_checkout", "open_store", "provide_images")) {
                api.reply(200, fixture("remove").replace("\"next_action\":{\"kind\":\"choose_items\"}",
                    "\"next_action\":{\"kind\":\"$kind\"}"))
                assertEquals(web, api.client.nextStep(session.removeChoice("r_1", "9f2c41d07a3b6e58", "c")), kind)
            }
        }
    }

    @Test
    fun aDroppedWriteIsSentOnce() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            api.reply(DROP, "")
            val thrown = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "rev") }
            assertEquals("network_error", thrown.code)
            assertTrue(thrown.writeMayHaveHappened)
            assertNull(thrown.cause)
            assertEquals(listOf("/headless/v1/returns/r_1/cancel"), api.sent.drop(1).map { it.path })
        }
    }

    @Test
    fun answersThatInviteAResendAreNotResent() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            for (status in listOf(408, 503, 421)) {
                val before = api.sent.size
                api.reply(status, "", mapOf("Retry-After" to "0"))
                assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "9f2c41d07a3b6e58") }
                assertEquals(before + 1, api.sent.size, "$status")
            }
        }
    }

    @Test
    fun aSlowWriteTimesOutAsUnclear() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session(api.client(300))
            api.reply(200, fixture("cancel"), delayMillis = 900)
            val thrown = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "rev") }
            assertEquals("timeout", thrown.code)
            assertTrue(thrown.writeMayHaveHappened)
            assertEquals("/headless/v1/returns/r_1/cancel", api.sent.last().path)
            assertEquals(2, api.sent.size)
        }
    }

    @Test
    fun errorsKeepOnlyValuesWithAKnownShape() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            val private = "Jane Doe <$SECRET_TEXT>"
            api.reply(409, """{"error":{"type":"$private","code":"#7001","param":"$private","reason":"7001",
                "next_action":{"kind":"$private","step":"$private","code":"$private","method":"$private",
                "mode":"$private","item_id":"$private","shipping_method_id":"$private","stage":9,
                "quote_fingerprint":"$private","confirmations":["$private"],"message":"$private"},
                "return":{"id":"r","revision":"$private","state":"draft","order_name":"#7001",
                "next_action":{"kind":"view_status"}}}}""")
            val thrown = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "rev") }
            assertEquals(NextAction("unknown"), thrown.nextAction)
            val kept = listOf(thrown.code, thrown.type, thrown.param, thrown.reason, thrown.currentRevision)
            assertEquals(listOf("unknown", null, null, null, null), kept)
            assertEquals(NextStep.ViewStatus("https://returns.example.com"), api.client.nextStep(thrown))

            api.reply(409, error("item_in_progress", ""","next_action":{"kind":"finish_item","item_id":"a--1f"}"""))
            val recovery = assertFailsWith<PostCoReturnsException> { session.cancel("r_1", "rev") }
            assertEquals(NextAction("finish_item", itemId = "a--1f"), recovery.nextAction)
        }
    }

    @Test
    fun aMalformedRotatedTokenReportsTheStatusAndAnUnclearWrite() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            val session = api.session()
            for (status in listOf(200, 201)) {
                api.reply(status, fixture("start").replace("\"sess_2\"", "\"a b\""))
                val thrown = assertFailsWith<PostCoReturnsException> { session.startReturn() }
                assertEquals("bad_response", thrown.code)
                assertEquals(status, thrown.status)
                assertTrue(thrown.writeMayHaveHappened)
            }
            api.answer("history")
            session.listReturns()
            assertEquals("sess_1", api.sent.last().headers["x-headless-session"])
        }
    }

    @Test
    fun aConfiguredTimeoutOutlastsOkHttpsTenSecondDefault() = runBlocking<kotlin.Unit> {
        FakeApi().use { api ->
            api.reply(200, fixture("configuration"), delayMillis = 11_000)
            assertTrue(api.client(20_000).configuration().available)
        }
    }

    @Test
    fun onlyAppKeysOverHttps() {
        val web = "https://returns.example.com"
        for ((url, key) in listOf("https://api.example.com" to "sk_live", "http://api.example.com" to "pk_a",
            "http://127.0.0.1" to "pk_a", "https://u:p@api.example.com" to "pk_a",
            "https://api.example.com?x=1" to "pk_a", "https://api.example.com" to "pk_a\r\nX: 1")) {
            val thrown = assertFailsWith<IllegalArgumentException> { PostCoReturns(url, key, web) }
            assertFalse(key in thrown.message.orEmpty())
        }
    }
}
