# Architecture (current implementation)

A map of the code as it stands. For the domain glossary see `docs/context.md`; for the
target build and rationale see `docs/update_spec.md`; for the prototype audit see
`docs/audit.md`. This file describes what the code **does today**, not what is planned.

## Principle

> Use AI where the input is human language. Use code where the output is money.

AI agents understand, investigate, propose and challenge. Deterministic Java does every
lookup, all the maths, every decision, and is the only code that writes to the database or
moves money. Every agent tool is read-only.

## Layering (hexagonal / ports-and-adapters)

Package root `com.sarbar.support`.

| Layer | Package | Rule |
|---|---|---|
| Domain model | `domain/model`, `domain/record` | Plain records/enums. No framework. |
| Domain ports | `domain/port/out` | Interfaces the domain depends on (repositories, agents, external services). |
| Domain services | `domain/service` (+ `saga`) | The logic: orchestration, referee, decision engine, facts, board, saga. No Spring/LangChain4j. |
| Adapters (out) | `adapter/out/persistence`, `adapter/out/agent`, `adapter/out/external` | JPA repositories, scripted + LLM agents, fake payment/coupon/notifier. |
| Config | `config` | Spring wiring (`DomainServiceConfig`, `LlmAgentConfig`). |

Agents come in two profiles behind the same ports: **`scripted`** (deterministic test
doubles, no model) and **LLM** (LangChain4j + Ollama `qwen3:8b`). The full flow runs on
scripted agents with no model calls.

## End-to-end flow

```mermaid
flowchart TD
    Msg["customer message"] --> Triage["TriageAgent.analyze<br/>→ TriageFinding"]
    Triage --> Route{"order referenced?"}
    Route -->|no / general| GH["GeneralHandler.handle<br/>→ approved answer / link / queue"]
    Route -->|yes| Open["CaseProcessor: open/find Case<br/>per-case lock"]
    Open --> Post["post PROBLEM(s) + MOOD + FACTS<br/>(FactsComputer)"]
    Post --> Loop["runLoop: Referee.decideNext(board, reacted)"]
    Loop --> Act{"NextAction.actor"}
    Act -->|RESOLUTION / BILLING| Spec["specialist.investigate(scopedView)<br/>→ PROPOSAL / WITHDRAWAL / HANDOFF / EVIDENCE_REPLY"]
    Act -->|RISK| Risk["riskAgent.evaluate<br/>→ CHALLENGE / VERDICT"]
    Act -->|DECISION_ENGINE| DE["DecisionEngine.decide → saga if EXECUTE+money"]
    Act -->|COMMUNICATOR| Com["communicator.compose → REPLY / HANDOFF_BRIEF"]
    Act -->|ESCALATE| Esc["ESCALATED post + Escalation row"]
    Act -->|DONE| Done["Case CLOSED, return reply"]
    Spec --> Loop
    Risk --> Loop
    DE --> Loop
    Com --> Loop
```

## Component responsibilities

| Class | Responsibility |
|---|---|
| `CaseProcessor` | Top-level orchestrator. Runs Triage, routes order vs general, opens the `Case` (per-case `ReentrantLock`), posts PROBLEM/MOOD/FACTS, then drives `runLoop` dispatching the referee's `NextAction`. Runs the saga on an EXECUTE decision with money. |
| `GeneralHandler` | Non-order messages: returns an approved answer / settings link / human-queue / refusal from `GeneralType`. No case, no board. |
| `FactsComputer` | Computes the `Facts` for an order (totals, delivery fee, payments, invoice lines, delivery dates/delay, membership, refundable amount) that Java posts as FACTS. |
| `CaseBoardService` | Append-only writes to `case_posts` and reads. Runs **arrival checks** before accepting a post. |
| `ScopedBoardView` | Per-agent redacted views of the board (`forResolution`, `forBilling`, `forRisk`, `forCommunicator`, `forReferee`). |
| `Referee` | Pure blackboard control: builds the agenda from agent triggers, picks one by priority then oldest waiting post, else resolves the quiet board. Returns a `NextAction`. |
| `DecisionEngine` | Pure function `board → Decision(EXECUTE / ESCALATE / ASK / DENY)`. All money maths; dedups identical proposals; caps the approved total at the refundable amount. |
| `SagaOrchestrator` | Executes the money path (`REFUND`, `COUPON_CREDIT`) against fake external adapters, logged in `saga_instances` / `saga_steps`. |

## Case board

- One append-only `case_posts` table. A row: `caseId, postId, author, type, content (typed record as JSON), evidenceIds, replyTo, createdAt`.
- Post types: `PROBLEM, MOOD, FACTS, PROPOSAL, WITHDRAWAL, HANDOFF, CHALLENGE, EVIDENCE_REPLY, VERDICT, DECISION, SAGA_STEP, ESCALATED, HUMAN_DECISION, REPLY, HANDOFF_BRIEF`.
- Java posts FACTS first; agents never fetch core facts themselves.
- **Arrival checks** (`CaseBoardService.addPost`, reject → caller escalates): every cited `evidenceId` exists in this case and is a citable type; `replyTo` exists in this case; a money `PROPOSAL`'s amount is a figure present in FACTS; a `WITHDRAWAL` targets the author's own proposal; an `EVIDENCE_REPLY` answers a challenge on the replier's own proposal.

## Referee — blackboard control loop

`Referee.decideNext(board, reacted)` is agent-agnostic: there is no `switch` on the latest
post. Each board agent's trigger is a pure check listing its waiting posts; the referee
builds the agenda, picks one, and `CaseProcessor` re-invokes it with the new board.

| Agent | Priority | Wakes on (waiting posts) |
|---|---|---|
| Resolution | 1 | uncovered non-payment PROBLEM (not ORDER_STATUS) · HANDOFF to it with no active proposal of that type · CHALLENGE on its active proposal with no EVIDENCE_REPLY |
| Billing | 1 | the same, for payment problem types / HANDOFF to Billing / challenges on its proposals |
| Risk | 2 | active money PROPOSAL with no VERDICT whose latest challenge (if any) is answered |

- **Pick order:** lowest priority number first (specialists before Risk), then the oldest
  waiting post (lowest id).
- **`reacted` set** (per `process()` run, in `CaseProcessor`): a waiting post offered to its
  agent is marked reacted after the run, so an agent that posts nothing is not offered it
  again. This lets the board go quiet and escalate instead of looping to the turn cap.
- **Coverage:** a problem is covered by an active (non-withdrawn) proposal of its type. A
  proposal of a type that was withdrawn, with none active, is treated as abandoned (not
  re-woken). ORDER_STATUS never wakes a specialist.
- **Quiet board** (empty agenda): no PROBLEM → escalate; only ORDER_STATUS → decision
  engine; any other problem still uncovered → escalate; otherwise → decision engine.
- **Tail:** a DECISION / ESCALATED / HUMAN_DECISION on the board routes to the Communicator;
  a REPLY / HANDOFF_BRIEF ends the case (DONE).
- **Limits (any one → escalate):** `MAX_TURNS` 20 agent runs; `MAX_HANDOFFS` 1 per case;
  `MAX_CHALLENGE_ROUNDS` 2 per proposal.

Pattern: classic blackboard. Trade-off: triggers currently live as methods inside `Referee`
(not yet separate knowledge-source beans), so adding an agent still edits `Referee`.

## Decision engine and money path

- `DecisionEngine.decide` is pure (no I/O): filters withdrawn proposals, requires a VERDICT
  on every active money proposal, counts identical (same action + amount) proposals once,
  escalates when the approved total exceeds the FACTS refundable amount or any verdict is
  REVIEW/HIGH_RISK or the amount is over `autoLimitPaise`.
- On EXECUTE with a money total, `CaseProcessor` sums the approved money proposals and runs
  one saga: `COUPON_CREDIT` when a `COUPON_NOT_APPLIED` proposal is present, else `REFUND`.
  A failed saga downgrades the decision to ESCALATE. The saga is logged and idempotent.

## Scripted agent behaviour (profile `scripted`)

Deterministic doubles used for the no-model end-to-end flow: Triage maps keywords to problem
types / mood / threat / human-request; Resolution and Billing propose fixes by problem type
(and decline as covered when a duplicate active proposal exists); Risk allows under ₹10,000
and flags HIGH_RISK at or above it (never challenges); Communicator uses one fixed template
per decision type.
