# EV charging controller: test plan

How the specification in [SPEC.md](SPEC.md) is verified: what is tested, and
when it is enough (sections 1 and 2, independent of the language), and how
the test environment is built (section 3). IDs (J1–J4, A1–A2, E1, P1–P4,
T1–T16, S1–S5) refer to SPEC.md and the scenarios below. Each scenario is
intended to run the real component threads and compare the resulting event log
with an expected log derived from the specification.

## 1. Criteria

The tests are adequate when:

1. **Coverage.** S1–S5 exercise all journeys J1–J4, alternative flows A1–A2,
   exception flow E1, and all state-machine transitions T1–T16 in M1 and M2.
   The matrix in section 2 records which scenario exercises each item.
2. **Property verification.** Every property P1–P4 is challenged. The actual
   log must match the expected log, including ordering and timing bounds.
   Expected logs are derived from SPEC.md and this test plan, never copied
   from program output. P1 is checked over the entire log, including events
   hidden by an expected-log wildcard.
3. **Design conformance.** Review `ChargerController` and `PowerCoordinator`
   decision functions against M1 and M2 in SPEC.md, transition by transition:
   guards, actions, next states and ignored events must match. Expected logs
   also check the component protocol. Repeat this review after every state
   machine or implementation change.
4. **Concurrency.** Run S5 ten times. Every run must match one of the allowed
   request-order outcomes and satisfy P1.

**Limitations.** These scenarios provide evidence for the specified cases,
not proof for every thread interleaving. They simulate missing power-change
confirmation and explicit hardware failure only; message loss/duplication,
meter faults and arbitrary communication delays are excluded (SPEC.md, X2).
An event hidden by an expected-log wildcard may go unnoticed unless it
violates P1 or a separate whole-log invariant.

## 2. Test scenarios

Each scenario is defined independently of implementation details. Inputs and
expected logs are to be stored in `scenarios/`; expected logs must be derived
from SPEC.md and these descriptions, never from program output. Power is
expressed in integer multiples of the fixed `POWER_STEP` for a run. Timing
bounds use `ALLOCATION_LIMIT`, `SHED_LIMIT` and `FAULT_TIMEOUT` from SPEC.md.
The threaded test setup uses `SPEED = 10`, `SLACK = 500 ms` and
`ACTUATION_TIME = 100 ms` for healthy fake hardware. Event times in expected
logs are converted back to real-system time.

### Coverage matrix

| Requirement / transition | S1 | S2 | S3 | S4 | S5 |
|---|---:|---:|---:|---:|---:|
| J1 — connect, charge, disconnect | ✓ |  |  |  |  |
| J2 — second vehicle obtains power |  | ✓ |  |  |  |
| J3 — wait, then obtain released capacity |  |  |  | ✓ |  |
| J4 — both charging points are exercised |  | ✓ |  |  | ✓ |
| A1 — FIFO wait for available budget |  |  |  | ✓ |  |
| A2 — grid limit falls and charging is reduced |  |  | ✓ | ✓ |  |
| E1 — failed or missing confirmation alarms |  |  | ✓ |  |  |
| P1 — granted allocation never exceeds current limit | ✓ | ✓ | ✓ | ✓ | ✓ |
| P2 — eligible waiting charger gets a step within bound | ✓ |  |  | ✓ | ✓ |
| P3 — power reduction confirmed within bound |  |  | ✓ | ✓ |  |
| P4 — failed/missing confirmation detected within bound |  |  | ✓ |  |  |
| M1 T1 — `Connected` requests power | ✓ | ✓ |  | ✓ | ✓ |
| M1 T2 — `Grant` commands setpoint | ✓ | ✓ |  | ✓ | ✓ |
| M1 T3 — matching `PowerApplied` | ✓ | ✓ |  | ✓ | ✓ |
| M1 T4 — `ReducePower` starts reduction |  |  | ✓ | ✓ |  |
| M1 T5 — positive reduction confirmed |  |  | ✓ | ✓ |  |
| M1 T6 — `Disconnected` commands zero | ✓ |  | ✓ | ✓ |  |
| M1 T7 — zero confirmed and allocation released | ✓ |  |  | ✓ |  |
| M1 T8 — timeout/failure enters latched `Fault` |  |  | ✓ |  |  |
| M2 T9 — request granted from available budget | ✓ | ✓ |  |  | ✓ |
| M2 T10 — insufficient-budget request queued |  |  |  | ✓ |  |
| M2 T11 — confirmed release serves FIFO head | ✓ |  |  | ✓ |  |
| M2 T12 — reduction confirmation frees reserved capacity |  |  | ✓ | ✓ |  |
| M2 T13 — lower limit revises ledger and starts shedding |  |  | ✓ | ✓ |  |
| M2 T14 — equal/higher limit updates budget and serves FIFO |  | ✓ |  |  |  |
| M2 T15 — shedding continues or completes after confirmation |  |  | ✓ | ✓ |  |
| M2 T16 — failed charger is quarantined |  |  | ✓ |  |  |

### Scenarios

#### S1 — One normal charging session (J1; P1, P2)

- **Setup:** grid limit is two `POWER_STEP`s; charger A is empty and healthy.
- **Inputs:** at 0 ms, connect a vehicle to A; after setpoint confirmation,
  leave it charging for 5,000 ms, then disconnect.
- **Expected behavior:** A requests and receives one step, applies it, then
  confirms zero on disconnect and releases the step. The log ends with the
  release; no alarm occurs. The grant is within `ALLOCATION_LIMIT`.
- **Transitions:** M1 T1, T2, T3, T6, T7; M2 T9 and capacity release.

#### S2 — Both chargers consume the available budget (J2, J4; P1)

- **Setup:** grid limit is two `POWER_STEP`s; both chargers are healthy.
- **Inputs:** connect a vehicle to A at 0 ms and to B at 1,000 ms; each asks
  for one step. Raise the grid limit to three steps at 3,000 ms, after both
  have been granted. Keep both connected until 5,000 ms after B's confirmation,
  then disconnect them 1,000 ms apart.
- **Expected behavior:** both receive one step and charge at the same time;
  the later grid-limit increase is recorded but causes no reduction;
  total allocation equals, but never exceeds, the two-step limit. Each
  confirmation and later release is logged; there are no reductions or alarms.
- **Transitions:** normal M1 request/grant/confirmation path on both
  controllers and M2 T9, T14.

#### S3 — Grid limit reduction and missing zero-power confirmation (A2, E1; P1, P3, P4)

- **Setup:** grid limit is four `POWER_STEP`s; A and B are each allocated two
  steps and both hardware drivers initially respond normally.
- **Inputs:** lower the grid limit to two steps. After both chargers confirm
  reductions from two steps to one, disconnect A. Configure A's hardware not
  to confirm its `SetPower(0)` command (`fault A 3 silent`, because the
  positive setpoint and reduction are its first two commands).
- **Expected behavior:** the coordinator revokes two steps in its ledger and
  orders both reductions. The confirmations show that physical setpoints now
  match the revised allocation, at or below the new limit within
  `SHED_LIMIT` (P3). A's subsequent zero-power command is not
  confirmed; A enters latched `Fault` and raises an alarm no later than
  `FAULT_TIMEOUT`. Its physical capacity is not reused. P1 holds over the
  whole log.
- **Transitions:** M1 T4, T5, T6 and T8; M2 T12, T13, T15 and T16.

#### S4 — Waiting charger served after a limit reduction and release (J3; A1, A2; P1, P2, P3)

- **Setup:** grid limit is two `POWER_STEP`s; A requests two steps and B
  requests one step, so B has to wait for capacity.
- **Inputs:** connect A at 0 ms and request two steps; connect B at 1,000 ms
  and request one step; lower the limit to one step at 2,000 ms. Once A has
  confirmed reduction to one step, disconnect A at 4,000 ms.
- **Expected behavior:** B is queued FIFO. The lower limit is observed while
  there is a waiter; A reduces to one step within `SHED_LIMIT`. Once A
  confirms zero on disconnect and releases its remaining capacity, the
  coordinator grants B one step within `ALLOCATION_LIMIT` of capacity
  becoming available. Neither ledger allocation nor physical capacity is
  double-counted.
- **Transitions:** M1 T1–T7 as applicable; M2 T10–T13 and T15.

#### S5 — Simultaneous requests at A and B (J4; P1, P2)

- **Setup:** grid limit is two `POWER_STEP`s; both chargers are empty and
  healthy.
- **Inputs:** connect a vehicle to A and a vehicle to B at 0 ms, so both
  requests race to the coordinator. Keep both connected for 5,000 ms after
  the later grant, then disconnect them 1,000 ms apart. Run this scenario ten
  times.
- **Expected behavior:** either A's request or B's request is processed first;
  both are eventually granted one step, and the actual log matches the
  corresponding ordering. P1 holds throughout and both eligible requests
  receive their grants within `ALLOCATION_LIMIT`.
- **Transitions:** M1 T1–T3 and M2 T9 on both charger instances; this stresses
  concurrent ordering rather than adding a new transition.

## 3. Test implementation

### 3.1 Test architecture

The tests drive the system from outside and judge it only by its log. One test
runs every scenario file through the test driver, checks P1 over the log, and
has [`tracecheck`](tracecheck/README.md) compare it with the expected log.

```mermaid
sequenceDiagram
    participant T as EvChargingTest
    participant F as scenarios/
    participant R as ScenarioRunner
    participant S as ChargingSystem
    participant C as RunContext
    participant K as tracecheck
    loop each scenario file
        T->>F: read name.txt
        T->>R: run(scenario, speed)
        R->>S: start(timing, settings, context)
        loop scripted actions, on the test's thread
            R->>S: PlugIn, Unplug, grid limit, to the fake hardware
            S->>C: log every message, with its time
        end
        R->>S: stop()
        C-->>R: the log
        R-->>T: the log
        Note over T: check P1 over the whole log<br/>write the actual log to target/scenarios/
        T->>K: expected log, actual log
        K-->>T: ok, or where they differ
    end
```

| Part | Where | Responsibility |
|---|---|---|
| Scenarios | `scenarios/` | a scenario file and an expected log for each scenario (section 3.3) |
| Test | `java/src/test/java/evcharging/EvChargingTest.java` | runs every scenario file; fails if it finds none; checks P1 over the whole log; writes `target/scenarios/<name>.actual.txt`; runs `tracecheck` with `--slack SLACK`; reports which alternative each run matched |
| M1 regressions | `java/src/test/java/evcharging/ChargerControllerTest.java` | checks the pure decision function ignores duplicate/out-of-order inputs, stops or replaces confirmation deadlines on matching transitions, and latches faults without releasing allocation |
| Test driver | `java/src/test/java/evcharging/ScenarioRunner.java` | reads a scenario file, starts the system with scaled times, plays the actions, stops the system and returns the log in system time |
| Checker | `tracecheck/tracecheck.py` | compares an actual log with its expected log, in order and within time bounds (Python 3.8 or later, standard library only) |
| Run every test | in `java/`: `mvn test` | compiler warnings are errors |

The test and the driver use the system only through `ChargingSystem.start`,
`stop` and the messages. The system never uses them.

To check by hand:
`python3 tracecheck/tracecheck.py --dir scenarios java/target/scenarios`.
With `--dir`, `tracecheck` exits with success when `scenarios/` has no expected
log, which is why the test must fail if it finds no scenario.

### 3.2 The fake environment

The driver plays the vehicles and the grid on the test's thread. It talks only
to `ChargerHardware` and `GridHardware`, whose behaviour is in SPEC.md,
section 3.6.

- Actions run at their scripted times, measured from the start of the run.
- Actions with the same time are sent one right after the other, in file order.
  Their effects may happen in either order (S5).
- The driver does not wait for the system: a time must leave enough margin for
  what the scenario expects to have happened before it.
- The run ends `SETTLE` after the last action. The driver then stops every
  thread and returns the whole log.

### 3.3 Scenario files and expected logs

A scenario file (`scenarios/<name>.txt`) has one item per line. Blank lines are
allowed and text after `#` is a comment. Words are case-sensitive and separated
by spaces. Times are in milliseconds of system time, before scaling.

```ebnf
file    = { line } ;
line    = [ setting | action ] [ "#" comment ] ;
setting = "initial_limit" "=" steps
        | "request" bay "=" steps
        | "actuation" "=" ms
        | "fault" bay number kind ;
action  = "plug" bay "at" ms
        | "unplug" bay "at" ms
        | "grid_limit" steps "at" ms ;
bay     = "A" | "B" ;
kind    = "silent" | "fail" ;
steps   = integer ;   (* 0 or more; at least 1 after "request" *)
number  = integer ;   (* 1 or more *)
ms      = integer ;   (* 0 or more, a multiple of SPEED *)
```

| Item | Meaning | Default |
|---|---|---|
| `initial_limit = n` | grid limit at the start, in power steps | none, required |
| `request A = n` | steps that controller A asks for when a vehicle connects | 1 |
| `actuation = ms` | time the charger hardware takes to apply a setpoint | `ACTUATION_TIME` |
| `fault A k silent` or `fail` | A's k-th `SetPower` gets no reply, or `HardwareFailure` | no fault |
| `plug A at t`, `unplug A at t` | a vehicle connects or disconnects at `t` | |
| `grid_limit n at t` | the grid limit becomes `n` at `t` | |

Settings hold for the whole run wherever they are written, and each may appear
once (for `request` and `fault`, once per bay). Actions are ordered by time, and
actions with equal times keep their file order. The driver rejects an unknown or
malformed line, reporting the file and line number. There is no setting for the
size of a power step, because all values are counted in steps.

Example:

```text
initial_limit = 3
request B = 2
fault B 1 fail          # B's first SetPower reports a failure
plug B at 0
unplug B at 4000
```

An expected log (`scenarios/<name>.expected.txt`) has one line per logged
message, written exactly as in SPEC.md, Table 4. A line `...` stands for any
number of messages and a line `or` separates alternatives. Without a final
`...`, nothing may follow the last line. A label (`t1:`) names a line, and a
later line may bound its time with `after <ms> of t1` (at least) or
`within <ms> of t1` (at most, plus `SLACK`). Name the required time of SPEC.md,
section 2.2, in a comment. The full notation is in
[tracecheck/README.md](tracecheck/README.md).

Expected logs are derived from SPEC.md and section 2, never from program output.

A scenario whose expected log has alternatives runs 10 times and the others
once. `REPEAT=n mvn test` runs each one n times. Scenarios run one after the
other, so that they do not delay each other's threads. Each actual log has the
format of an expected log, with each message's time as a comment (`# 120 ms`).

### 3.4 Testing on real threads

Everything runs on real threads and the real clock, `SPEED` times faster than
real time. The system does not know it (SPEC.md, D9): the driver divides the
required times, `ACTUATION_TIME` and the action times by `SPEED`, and multiplies
the times in the log back, `StartTimer` durations included. `SPEED` must divide
1000.

| Name | Value (system time) | Real time at `SPEED` | Meaning |
|---|---:|---:|---|
| `SPEED` | 10 | | acceleration factor |
| `SLACK` | 500 ms | 50 ms | how late a `within` line may be beyond its bound (`tracecheck --slack`) |
| `ACTUATION_TIME` | 100 ms | 10 ms | healthy charger hardware: time to apply a setpoint |
| `SETTLE` | 4 000 ms | 400 ms | wait after the last action: `FAULT_TIMEOUT` plus 2 s |

Threads can be late by tens of milliseconds, so:

- Independent events are scripted at least 500 ms apart. Where several orders
  remain possible, the expected log allows each one, with `or` or `...`.
- A `within` bound allows `SLACK` more than the requirement. An `after` bound
  allows nothing less, so `StartTimer` is logged before the deadline is set.
- A failure may not repeat: run it again with `REPEAT` and read the actual log.
