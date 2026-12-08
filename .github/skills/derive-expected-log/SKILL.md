---
name: derive-expected-log
description: Derives an EV charging scenario's expected log as an independent oracle from SPEC.md, TEST.md, its input file, and tracecheck notation; never reads implementation or actual logs.
---

# Derive an expected log for EV charging

An expected log states what the specification requires. Treat the
implementation as unknown so it cannot bias the oracle.

## Read only

- `SPEC.md`: requirements and time constants (section 2), message vocabulary
  and exact log forms (section 3.1), M1 and M2 transitions and ignored events
  (sections 3.1 and 3.3), hardware behavior (section 3.6).
- `TEST.md`: the selected S1–S5 description and scenario/log rules.
- `scenarios/<name>.txt`: the scenario's configuration and timed actions.
- `tracecheck/README.md`: labels, alternatives, bounds and wildcard notation.

Do not open source code, tests, or `target/`. If a required log line cannot be
derived from these documents, stop and identify the missing or conflicting
specification detail.

## Derivation rules

1. Follow the scenario's timed actions and hardware behavior in order.
   Vehicle actions go to the corresponding `ChargerHardware`; grid-limit
   actions go to `GridHardware`. External driver-to-hardware actions are not
   logged unless Table 4 explicitly says otherwise.
2. Write each logged component message exactly once in the Table 4 format:
   charger-controller inputs/outputs use `In(A, ...)` and `Out(A, ...)`, and
   coordinator inputs/outputs use `CoordIn(...)` and `CoordOut(...)`.
3. Apply M1 and M2 exactly. After a controller input, write the transition's
   outputs in order and annotate the transition ID. Account for the allocation
   ledger, FIFO queue, reserved physical capacity, reduction commands and
   confirmations. Log ignored messages without inventing actions.
4. Respect power values in integer `POWER_STEP` units. Include all relevant
   SetPower/PowerApplied events, RequestPower/Grant or FIFO wait, confirmed
   ReductionConfirmed/Release, grid-limit changes, and fault/alarm messages.
5. For each required timing property, label the event that starts the bound
   and constrain the required result using `within <ms> of t1` (including
   TEST.md's SLACK rule) or `after <ms> of t1`. Name the property and constant
   in a comment, such as `# P3: SHED_LIMIT`.
6. When simultaneous inputs can be accepted in either order, list each
   allowed outcome with `or`, or use `...` only for messages that genuinely
   do not affect what the test checks. Never choose an order because it seems
   likely in a thread schedule.
7. End with `...` only when later messages are immaterial. Otherwise the end
   of the expected log asserts that no additional messages occur.

## Output

Write `scenarios/<name>.expected.txt`. Begin with a comment naming S1–S5 and
the journeys, flows, properties and M1/M2 transitions checked. Then list the
required log in order, annotating transition IDs, named time bounds, race
alternatives and any interpretation needed. If the specification is
incomplete or internally inconsistent, stop before guessing.
