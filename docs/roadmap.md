# Roadmap

V1 is complete as described in the [specification](v1/specification.md). Everything below is an idea without a date. An idea moves forward only when it has a concrete use.

## Useful next steps

| Idea | Why | Not before |
|---|---|---|
| Choose a license | Others cannot use the code without one | Owner's decision |
| Metrics (attempts, dead letters, age of unknown outcomes) | Operators should not have to ask | Someone runs KnotPay for longer than a demo |
| Load tests with published method and hardware | There are no performance numbers today | There is a question they should answer |
| Expiry of idempotency keys and old data | The database only grows | A use that lasts longer than a demo |
| A simulator that imitates one real provider's API | Could test the code of others, which KnotPay cannot do | Several people ask for it |

## Larger experiments from the original concept

KnotPay began as a multi-language concept. The empty folders are gone, the ideas are kept here.

| Idea | Condition |
|---|---|
| Message broker (RabbitMQ first) as a second `EventTransport` | The outbox and inbox stay as they are; only the transport changes |
| **Ouroboros**: broader fault injection, input fuzzing, a stored collection of past failures | `ResilienceIT` is the first small version |
| Parallel load generator in Go | Together with the load tests |
| Input data from Python, rules in Ruby, experiments in Mojo | Each needs a contract and a reason that Java does not cover |
| Read-only dashboard | The operations API is not enough for a real user |

## Outside the model

Refunds, cancellation, separate capture, fees, payouts, currency conversion and a double-entry ledger would need a new design, not an extension.

Processing real payments is not planned.
