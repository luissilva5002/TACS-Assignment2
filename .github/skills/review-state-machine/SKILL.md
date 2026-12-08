---
name: review-state-machine
description: Reviews Java EV charging onInput decision functions against M1 ChargerController and M2 PowerCoordinator, transition by transition, including ignored messages. Reports differences without editing code or diagrams.
---

# Review an EV charging decision function against its state machine

The specification requires each active component to decide with a pure
function and execute actions on its own thread (D4). This review checks
whether the implementation matches the M1 or M2 model exactly.

## Steps

1. Read `SPEC.md` sections 3.1 and 3.3, the relevant state machine, Table 4,
   and the documented coordinator accounting and ignored events. Read TEST.md
   section 2 only if scenario coverage is needed to explain a finding.
2. Identify the target function: `ChargerController.onInput` for M1 or
   `PowerCoordinator.onInput` for M2. Inspect that function and only the
   minimal declarations needed to understand its input/output types; do not
   review unrelated implementation.
3. List every transition by ID. For each, compare source state, input and
   guard, actions in order, and resulting state. Check both M1 and M2 IDs and
   identify which property or flow each transition serves.
4. Check the reverse direction: every implementation branch must be a
   specified transition or an explicitly ignored input. Identify any missing,
   extra, or unreachable branch.
5. For every state, enumerate messages without a transition and verify that
   the function produces no action and no state change for them. Note which
   ignored messages can occur in ordinary operation (for example, duplicate
   connection reports, stale power confirmations, duplicate requests, stale
   releases, or unmatched reduction confirmations).
6. Confirm the decision function performs no I/O, queue operation, clock
   read, sleep, thread operation, or access to mutable state owned by another
   component.
7. Do not edit the implementation or specification. If the specification
   itself is contradictory or incomplete, report that before judging the
   implementation.

## Output

Return a table with one row per transition: ID; source state and input/guard;
specified actions and next state; implementation location; verdict. Then list
ignored inputs by state, any extra branches, purity violations, and the
concrete mismatches to address. End with a verdict: conforms, or list the
difference without changing either artifact.
