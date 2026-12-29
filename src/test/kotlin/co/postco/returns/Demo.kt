package co.postco.returns

import kotlinx.coroutines.runBlocking

fun main(): Unit = runBlocking {
    FakeApi().use { api ->
        api.playRefund()
        val step = refundFirstItem(api.client, "1001", "customer@example.com") { quote ->
            println("Quote: refund ${quote.balance.amount.cents} ${quote.balance.amount.currency} cents")
            true
        }
        api.sent.forEach { println("${it.method} ${it.path}") }
        println("Next step: $step")
    }
}
