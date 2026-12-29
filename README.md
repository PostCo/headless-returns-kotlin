# PostCoReturns for Kotlin

**Developer preview `0.1.0-preview.2`.** The API can change between previews. Live API access isn't
generally available yet. Until you have it, you can run the [offline demo](#try-it-offline).

A Kotlin library for PostCo headless returns in your Android app. It calls PostCo directly with your
store's **public app key** (`pk_…`). It has no UI, stores nothing and logs nothing.

Never put a secret server key in an app. The library refuses any key that doesn't start with `pk_`.

You can build and run this preview locally for evaluation. See [LICENSE](LICENSE).

## What it does

Store configuration, order lookup, start or resume a return, order questions, items, reasons, item
questions, refunds, same-product exchanges, shipping (with address correction), quote, submit, status,
history, remove a choice and cancel.

## Try it offline

You need JDK 17. The included Gradle wrapper downloads Gradle 8.14.3 and the dependencies on the
first run, so that run needs a network. The demo and tests never call PostCo.

```sh
./gradlew demo
./gradlew check
```

The demo runs a refund against a fake API on `127.0.0.1`. All its data is made up
(`src/test/resources/fixtures`), so passing tests don't show that a live store behaves the same way.
Add `--offline` once everything has been downloaded.

## Install

Download the [Maven ZIP](https://github.com/PostCo/headless-returns-kotlin/releases/download/0.1.0-preview.2/postco-returns-0.1.0-preview.2-maven.zip)
and unzip it into a folder called `postco-preview` at the root of your project. Add the folder to
`dependencyResolutionManagement.repositories` in `settings.gradle.kts` alongside `mavenCentral()`.

```kotlin
maven {
    url = uri("postco-preview")
    content { includeGroup("co.postco") }
}
```

Alternatively, build from a clone of this repository and install to your local Maven repository.

```sh
./gradlew publishToMavenLocal
```

For that local build, add the repository in your app's `settings.gradle.kts`.

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("co.postco") } }
        google()
        mavenCentral()
    }
}
```

With either method, add this dependency to your app module.

```kotlin
dependencies { implementation("co.postco:postco-returns:0.1.0-preview.2") }
```

It's built with Kotlin 2.2.20, targets Java 8 bytecode and Android 5.0 (API 21) or later, and needs the
`INTERNET` permission. It depends on OkHttp, kotlinx.serialization and coroutines. `./gradlew check` tests on the
JVM and checks calls against API 21 signatures; it hasn't been run on an Android device or emulator.

`./gradlew distMaven` writes the jar, sources, Javadoc, POM and checksums in Maven repository layout to
`build/maven-repo`, and zips them into `build/distributions`. The files aren't signed.

## A refund, start to finish

With live access, PostCo gives you the API address and the app key. `returnCenterUrl` is your store's web return center,
which the API never sends. Calls are `suspend` functions that do their own work off the main thread. The
tests run these two functions as written.

```kotlin
import co.postco.returns.*

val postco = PostCoReturns(
    baseUrl = "https://api.example.com",
    publicAppKey = "pk_your_public_app_key",
    returnCenterUrl = "https://returns.example.com",
)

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
```

A same-product exchange replaces the refund choice:

```kotlin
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
```

## Follow the next step

Call `postco.nextStep(...)` with any answer or `PostCoReturnsException`. It reads the call's own next
action before the return's, and picks the safe choice for anything the app can't do.

| `NextStep`                     | What your app does                                                                           |
| ------------------------------ | -------------------------------------------------------------------------------------------- |
| `InApp(step, action)`          | Show that step. `action` has its `itemId`, `stage`, `confirmations` and so on.               |
| `CorrectAddress`               | Let the customer fix the address, then call `correctAddress`.                                 |
| `ViewStatus`                   | Show the return. If `returnCenterUrl` is set, offer that link too.                           |
| `UseReturnAddress`             | Ask the customer, then quote again with `useReturnAddress = true` and no replacement address. |
| `ChangeReplacementAddress`     | The quote was refused. Change or drop `replacementAddress` before quoting again.             |
| `HostedReturnCenter(url)`      | Open the web return center.                                                                  |
| `ContactStore`                 | Offer your store's contact details.                                                          |
| `LookUpAgain`                  | The session ended. Look the order up again.                                                  |
| `ShowError(retryAfterSeconds)` | Show an error. Wait that long before trying again.                                           |

`nextStep` opens the web return center when an answer requires an input this library can't send. An input
that doesn't say `required: false` counts as required.

For exchanges, `quote.replacementShipping` has the rate options, the selected rate and the destination. Pass
an option's name as `QuoteRequest.exchangeShipping` to change it.

A quote whose `payment.action` is `invoice_later` can be submitted in the app: nothing is due now and an
invoice follows. Once `getReturn` shows `payment_required`, card or invoice, open the web return center.

When an action lists `exchange_address` in `confirmations`, ask the customer to confirm the address and send
`confirmAddress = true` to `submit`.

To correct an address, `address2` has three meanings: `SecondLine.Keep` leaves it out of the request,
`SecondLine.Clear` sends `null`, and `SecondLine.Value("Unit 2")` replaces it.

## Errors and retries

Calls throw `PostCoReturnsException`. Branch on `code` and `status`. It carries no key, token, contact,
address, order name or API message text. On `stale_revision` it has `currentRevision` and `currentState`:
read the return again, show what changed, then retry. An error's `nextAction` keeps only values
of a known shape. A retired API version (`version_required`, `version_not_supported`) opens the web return
center. Successful answers do hold order data, so take care
what you log.

The library sends each request once. When `writeMayHaveHappened` is true (timeout, dropped connection,
server error, `408`, `499`, unreadable answer), call `getReturn` before doing anything else. Cancelling the coroutine
doesn't recall a request that was already sent, so read the return then too. If `startReturn` got no
answer, call it again: it resumes the draft.

Run one write at a time on a session. Sessions last 30 minutes and live only in memory.

## Limitations

These open the web return center:

- Refund methods the app can't save, such as `online_bank_transfer`. Check `offer.canSaveInApp` and offer
  the web return center for the others.
- Card payments and saved cards, and anything that needs bank details.
- Reason photos. A store that requires them for a reason can't finish that reason in the app.
- Choosing a different product, exchanging in the online store, and instant exchange payment.

Not included yet: the fit step, tracking, labels and documents, drop-off locations, editing a submitted
return, gift returns, warranty claims, protection claims and withdrawals.
