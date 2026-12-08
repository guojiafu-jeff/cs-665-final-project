
| CS-665       | Software Design & Patterns |
|--------------|----------------------------|
| Name         | Jiafu Guo                  |
| Date         | 12/08/2026                 |
| Course       | Fall 2026                  |
| Assignment # | Final Project              |

# Project Overview

**The problem.** Someone who uses AI heavily for a few weeks (finals week, for example) and
hardly at all for the rest of the year has two options today, and neither fits. Subscriptions
cost money in the months they are not used, run into usage limits in the weeks they are used
most, and each one covers a single company's models, so text, images and video mean several
subscriptions. Pay-per-use APIs charge the right way, but they are made for developers: the
user needs an API key, has to know model ids and has to read prices per token.

**The idea.** Put pay-per-use behind something an ordinary user can use: one entry, one wallet,
the mainstream models, pay for what you use. The idea brings four problems of its own, and
each of them became a feature:

| Problem | Feature |
|---|---|
| An ordinary user does not know model ids. | **Tiers**: the user picks saver, balanced or best and the app picks the model. |
| Pay-per-use can get expensive, and the cost is not known in advance. | **Budget control**: a confirmation line for a single request and a spending limit for a period of time, both set by the user. |
| A quote for every message is too much information. | **A quote only when it matters**: text is sent at once; an image or a video has an exact price, and only an expensive one asks first. |
| Several providers stand behind the app, and any of them can fail. | **Failover**: the next provider takes over and the user does not have to know. |

**This project** is the backend of that app, the part that decides what happens to one request:

1. pick the model (by tier, or the model the user named);
2. work out the highest possible cost;
3. ask the user to confirm an expensive image or video;
4. refuse the request if it would pass the spending limit the user set;
5. put the money on hold, and afterwards charge what was really used or give the hold back;
6. call a provider of the model, and move on to the next provider when one fails.

These six steps are the six links of a **Chain of Responsibility**, the main pattern of the
project. Builder, Callback, Circuit Breaker, Strategy, Facade and Repository work with it.

The providers are simulated in memory, so the project needs no network and no key. There is no
user interface: the functionality is shown by 71 JUnit tests and by a short console demo
(`Main`).

# GitHub Repository Link:
https://github.com/guojiafu-jeff/cs-665-final-project

# Implementation Description

## Design overview

| Package | Classes | Responsibility |
|---|---|---|
| `edu.bu.met.cs665.core` | `GenerationRequest` (with `Builder`), `GenerationResult`, `GenerationListener`, `Money`, `Usage`, `Modality`, `Tier` | The types every other package uses: request, result, money, usage, callback. The data types cannot change once created. |
| `edu.bu.met.cs665.catalog` | `ModelCatalog`, `ModelSpec`, `PricingRule`, `PerTokenPricing`, `PerImagePricing`, `PerSecondPricing` | Which models exist, which providers offer them and what they cost. |
| `edu.bu.met.cs665.wallet` | `Accounts`, `Wallet`, `BudgetPolicy`, `Ledger`, `InMemoryLedger`, `LedgerEntry` | The user's money: hold, settle or release, the ledger, and the user's budget settings. |
| `edu.bu.met.cs665.provider` | `ModelProvider`, `SimulatedProvider`, `ProviderResult`, `ProviderException`, `CircuitBreaker`, `ProviderRegistry` | Calling a provider, and remembering which providers are failing. |
| `edu.bu.met.cs665.routing` | `RoutingHandler`, `RoutingContext` and six handlers | The chain a request travels. |
| `edu.bu.met.cs665` | `GenerationService`, `Main` | The single entry of the backend, and the demo. |

The packages depend on each other in one direction only: `core` depends on nothing; `catalog`,
`wallet` and `provider` depend on `core` only and do not know each other; `routing` uses all
four; a user interface builds a request with the `core` types and calls `GenerationService`.

```java
GenerationService service = new GenerationService(catalog, providers, accounts);
service.topUp("jeff", Money.ofDollars("5.00"));

GenerationRequest request = GenerationRequest.builder("jeff", Modality.IMAGE, "a red bike")
        .tier(Tier.BEST).build();
Optional<Money> price = service.quote(request);          // known before sending
GenerationResult result = service.generate(request, text -> System.out.print(text));
```

## The chain

`GenerationService.buildChain` links the handlers once for each kind of content:

```java
private RoutingHandler buildChain(Modality modality) {
    RoutingHandler first = new ModelSelectionHandler(catalog);
    RoutingHandler last = first.linkTo(new EstimateHandler());
    if (modality != Modality.TEXT) {
        last = last.linkTo(new ConfirmationHandler(accounts));
    }
    last.linkTo(new SpendingLimitHandler(accounts))
        .linkTo(new BillingHandler(accounts))
        .linkTo(new ProviderHandler(providers));
    return first;
}
```

| # | Handler | What it does | How it can end the request |
|---|---|---|---|
| 1 | `ModelSelectionHandler` | Asks the catalog for the model and writes it into the `RoutingContext`. | `REJECTED` / `NO_MODEL` |
| 2 | `EstimateHandler` | Asks the model's pricing rule for the highest possible cost and writes it into the context. | never |
| 3 | `ConfirmationHandler` | Image and video only: a price above the user's confirmation line needs a confirmation. | `NEEDS_CONFIRMATION` with the price |
| 4 | `SpendingLimitHandler` | Adds up what was charged in the user's time window, what is on hold and this estimate. | `REJECTED` / `SPENDING_LIMIT` |
| 5 | `BillingHandler` | Puts the estimate on hold, passes the request on, then charges the real cost or releases the hold. | `REJECTED` / `INSUFFICIENT_BALANCE` |
| 6 | `ProviderHandler` | Calls the providers of the model one after another, asking each provider's circuit breaker first. | `COMPLETED`, or `FAILED` / `PROVIDERS_UNAVAILABLE` or `REFUSED` |

Every handler does one of two things: it answers the request itself, which ends the chain, or
it calls `passOn(context)`. A handler never knows which handler comes next.

## Product rules

The comments in the code and in the tests refer to these rules by number (`Product rule 7`).

| # | Rule | Where |
|---|---|---|
| 1 | A request that names no tier gets the balanced tier. | `ModelCatalog.modelFor` |
| 2 | A request that names a model skips the tier. | `ModelCatalog.modelFor` |
| 3 | Text is sent at once: no quote and no confirmation. | the text chain has no `ConfirmationHandler` |
| 4 | A text answer has at most 1024 output tokens unless the request sets another number. | `GenerationRequest` |
| 5 | The price of an image or a video is known before it is sent. The user is asked to confirm only a price above the confirmation line ($1.00 unless the user changes it). | `EstimateHandler`, `ConfirmationHandler` |
| 6 | A request that would take the spending of a period of time over the spending limit is rejected until the user changes the setting. The user sets both the amount and the period ($10.00 in 24 hours to start with). | `SpendingLimitHandler`, `BudgetPolicy` |
| 7 | A request is rejected when the balance cannot cover the hold. | `BillingHandler`, `Wallet.hold` |
| 8 | Only a completed request is charged. A failed, rejected or unconfirmed request costs nothing. | `BillingHandler` |
| 9 | When a provider fails (timeout, rate limit, outage), the next provider of the model is tried automatically. | `ProviderHandler` |
| 10 | A provider that failed 3 times in a row is not tried for the next 30 seconds. | `CircuitBreaker`, `ProviderRegistry` |
| 11 | When a provider refuses the content, no other provider is tried and the user is told. | `ProviderHandler` |
| 12 | When a provider fails after text has started to arrive, no other provider is tried and nothing is charged. | `ProviderHandler` |
| 13 | The price in the catalog is the price the user pays. | `ModelSpec` |
| 14 | A model has one price, whichever provider serves the request. | `ModelSpec`: the pricing rule belongs to the model, not to an offer |
| 15 | The charge is never higher than the hold, so for an image or a video the quote is the most that is charged. | `BillingHandler`, `Wallet.settle` |
| 16 | The user picks the kind of content (text, image, video). The backend never guesses it from the prompt, so it is a required value of a request. | `GenerationRequest.builder` |

## Design patterns

**Chain of Responsibility (main pattern, not covered in class).**

| Role | Class |
|---|---|
| Handler | `RoutingHandler` (abstract): keeps the next handler, `linkTo`, `handle`, `passOn` |
| Concrete Handler | `ModelSelectionHandler`, `EstimateHandler`, `ConfirmationHandler`, `SpendingLimitHandler`, `BillingHandler`, `ProviderHandler` |
| Client | `GenerationService`: builds the chains and gives each request to the first handler |

Why it fits: a request passes several independent checks, each of them may end it, the checks
differ by kind of content (text has no confirmation step), and more steps will come (content
moderation, converting an input a model cannot read). Without the pattern this is one long
method full of `if` statements that has to be edited for every new step. One note on the form:
this is the "pipeline" form of the pattern. A request normally passes all the handlers and each
of them adds something, and `BillingHandler` also works after the rest of the chain has
returned (it settles or releases the hold). In the textbook form exactly one handler handles
the request.

**Builder (not covered in class).** `GenerationRequest.Builder`. A request has three required
values and seven optional ones, and some options only belong to one kind of content (a number
of images for a text request is an error). The builder collects the values, `build()` checks
them all in one place, and the finished request cannot change, so an invalid request cannot
exist.

**Callback (not covered in class).** `GenerationListener`. Text has to reach the user while
`generate` is still running, and a video reports progress for minutes. The caller passes a
listener in and the provider calls it back. `ProviderHandler` puts its own small listener in
between to learn whether text was already shown (product rule 12).

**Circuit Breaker (not covered in class).** `CircuitBreaker`, one for each provider, kept by
`ProviderRegistry`. Closed, then open after 3 failures in a row, half open after 30 seconds,
closed again after one success. `ProviderHandler` asks the breaker before every call, so a
provider that is down is skipped instead of being tried by every request.

**Strategy (covered in class).** Strategy: `PricingRule`. Concrete Strategy: `PerTokenPricing`,
`PerImagePricing`, `PerSecondPricing`. Context: `ModelSpec`. Text is charged by tokens, images
by the piece and video by the second; the chain only ever calls `estimate` and `actual`.

**Facade (covered in class).** Facade: `GenerationService`. Subsystem classes: the five
packages behind it. A user interface needs one object and eight methods.

**Repository (not covered in class).** `Ledger` with `InMemoryLedger`. The wallet only knows the
interface, so a ledger kept in a database is one new class.

Considered and not used: State classes for the breaker (each state has two or three lines of
behavior, an `enum` is clearer); Observer (a request has exactly one receiver, a callback is
enough); Singleton (catalog, registry and accounts are passed in, so every test builds a fresh
set).

## Flexibility

- **A new provider** is one class that implements `ModelProvider`, one `register` call and one
  offer in the catalog. Nothing in `routing` or `wallet` changes
  (`testANewProviderNeedsOneClassAndOneCatalogLine`).
- **A new model** is one `ModelSpec` in the catalog.
- **A new way of charging** (for example per minute of audio) is one class that implements
  `PricingRule`.
- **A new step for every request** is one subclass of `RoutingHandler` and one line in
  `buildChain`. Removing a step is deleting that line. A kind of content can have a chain of
  its own, as text already has.
- **Another place to keep the ledger** is one class that implements `Ledger`.
- **The user's limits** (confirmation line, spending limit, time window) are data
  (`BudgetPolicy`) and can change while the program runs.

## Simplicity and understandability

- Each handler makes one decision; the longest one is about 130 lines with its comments.
- The packages depend on each other in one direction, so each one can be read and tested alone.
- The value types are records or final classes that cannot change after they are created.
- Money is a whole number of millionths of a dollar (`Money`), so there are no rounding errors.
- A result has one of four statuses (`COMPLETED`, `NEEDS_CONFIRMATION`, `REJECTED`, `FAILED`)
  and a reason, so the caller never has to catch an exception to learn that a request was
  refused.
- Every file and every method has a documentation comment, and the comments name the product
  rule they implement.

## Avoiding duplicated code

- "Pass the request on, or stop" exists once, in `RoutingHandler.passOn`.
- The three chains are built by one method, `buildChain`, not written out three times.
- The rule that picks a model exists once, in `ModelCatalog.modelFor`. The chain and `quote()`
  both use it, so a quote and the real request cannot disagree.
- The price arithmetic exists once in each pricing rule and serves both the estimate and the
  real cost.
- Counting failures exists once, in `CircuitBreaker`; every provider gets one.
- The balance is worked out from the ledger entries; the ledger stores no balance of its own.

Why it matters: a rule that exists in one place is changed in one place and tested once. Here
it is also about money: if the quote and the charge were computed by two copies of the same
rule, they would sooner or later differ.

## Tests

71 JUnit tests in 11 classes, run with `mvn clean test`.

| Test class | Tests | What it shows |
|---|---|---|
| `TestGenerationService` | 19 | End to end through the facade: streaming and charging, quote equals charge, confirmation, spending limit, failover, circuit breaker, refusal, no charge on failure, adding a provider. |
| `TestRoutingHandler` | 3 | The chain itself: order, stopping, a chain that ends without a result. |
| `TestMoney`, `TestGenerationRequest` | 5, 7 | Money arithmetic; the builder and its checks. |
| `TestPricingRule`, `TestModelCatalog` | 4, 6 | The three pricing rules; picking a model by tier or by id. |
| `TestWallet`, `TestAccounts` | 9, 3 | Hold, settle, release, the ledger; one wallet and one policy for each user. |
| `TestSimulatedProvider`, `TestCircuitBreaker`, `TestProviderRegistry` | 5, 7, 3 | The simulated provider; the three states of the breaker; one breaker for each provider. |

## Known limitations

- The providers are simulated. A real provider is one more class that implements
  `ModelProvider`; none is included.
- The ledger is kept in memory and is gone when the program ends.
- The tests are single-threaded. The wallet, the registry and the breaker use `synchronized`
  methods, but several requests at the same time were not tested.
- There is no timeout around a provider call; a real provider class has to time out itself.

## Use of AI assistance

- Based on my requirements, AI helped me choose the design patterns that were new to me
  (Builder, Circuit Breaker, Chain of Responsibility) and explained them to me.
- AI helped me write most of the functional tests.
- AI helped me write the simulated provider (`SimulatedProvider`).
- AI helped draw the UML diagram and format this README file.

# UML Class Diagram

![UML class diagram](uml/UML.png)

The same diagram as a PDF: [uml/UML.pdf](uml/UML.pdf). It shows the classes that carry the
design. Small value types and enums (`Money`, `Usage`, `GenerationResult`, `BudgetPolicy`,
`LedgerEntry`, `ProviderResult`, `ProviderException`, `Modality`, `Tier`) and `Main` are left
out.

# How to compile and run

```bash
mvn clean compile
```

```bash
mvn clean test
```

Run the demo (five requests, then the ledger):

```bash
mvn compile exec:java
```

The demo prints, among other lines:

```
3. Video above the confirmation line: asks first, runs once confirmed
   NEEDS_CONFIRMATION model=video-balanced provider=null cost=$1.20 reason=null
   COMPLETED model=video-balanced provider=alpha cost=$1.20 reason=null
4. Provider alpha is down: beta takes over and the user is charged once
   ...
   COMPLETED model=text-balanced provider=beta cost=$0.000081 reason=null
5. A video the balance cannot cover: rejected, nothing is charged
   REJECTED model=null provider=null cost=$0.00 reason=INSUFFICIENT_BALANCE
Balance: $3.719838
```

# Project Template Notes

The sections below come from the CS-665 Java project template and describe the build setup.

## Features included

- Java 25 Maven configuration with `maven.compiler.release` set to `25`
- Log4j 2 logging configuration in `src/main/resources/log4j2.xml`
- JUnit testing support
- JaCoCo coverage reports
- SpotBugs static analysis
- Checkstyle configuration under `config/`

## Prerequisites

Before building, install:

- Java 25 JDK
- Apache Maven 3.9 or newer

Check your environment with:

```bash
java -version
mvn -version
```

If Maven reports an older Java version, update `JAVA_HOME` and `PATH` so Maven uses JDK 25. For example on macOS:

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
mvn -version
```

## Build and run

Compile the project:

```bash
mvn clean compile
```

Run the unit tests:

```bash
mvn clean test
```

Generate coverage and build reports:

```bash
mvn clean verify
```

Run the demo:

```bash
mvn compile exec:java
```

Launch the SpotBugs GUI:

```bash
mvn spotbugs:gui
```

Generate the Checkstyle report:

```bash
mvn checkstyle:checkstyle
```

## Useful reports

After running verification, inspect the generated reports in the `target/` directory:

- JaCoCo: `target/site/jacoco/index.html`
- Checkstyle HTML: `target/site/checkstyle.html`

## Notes

SpotBugs reports no findings for this project. Most Checkstyle warnings concern the 4-space
indentation used throughout the project.
