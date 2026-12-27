package co.postco.returns

/** Queues made-up answers for `refundFirstItem`, up to the refund choice. */
fun FakeApi.playRefundUpToSelection() {
    answer("lookup", 201)
    answer("start", 201)
    answer("questions")
    answer("items")
    answer("item", 201)
    reply(200, fixture("item").replace("\"kind\":\"choose_reason\"", "\"kind\":\"choose_method\""))
}

fun FakeApi.playRefund() {
    playRefundUpToSelection()
    answer("selection", 201)
    reply(200, fixture("shipping").replace("\"required_contact_fields\":[\"phone\"]", "\"required_contact_fields\":[]"))
    answer("quote")
    answer("submission")
}
