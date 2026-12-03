# EV charging controller: test plan

How the specification in [SPEC.md](SPEC.md) is verified: what is tested, and
when it is enough (sections 1 and 2, independent of the language), and how
the test environment is built (section 3). IDs (J1–J4, A1–A2, E1, P1–P4,
T1–T15, S1–S5) refer to SPEC.md and the scenarios below. Each scenario is
intended to run the real component threads and compare the resulting event log
with an expected log derived from the specification.

## 1. Criteria

The tests are adequate when:

1. **Coverage.** S1–S5 exercise all journeys J1–J4, alternative flows A1–A2,
   exception flow E1, and all state-machine transitions T1–T15 in M1 and M2.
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
| M2 T11 — available capacity serves FIFO head |  |  |  | ✓ |  |
| M2 T12 — limit falls while managing, shedding begins |  |  | ✓ |  |  |
| M2 T13 — limit falls while requests are queued |  |  |  | ✓ |  |
| M2 T14 — further reduction required after confirmation |  |  | ✓ |  |  |
| M2 T15 — shedding reaches limit |  |  | ✓ | ✓ |  |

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
  for one step. Keep both connected until 5,000 ms after B's confirmation,
  then disconnect them 1,000 ms apart.
- **Expected behavior:** both receive one step and charge at the same time;
  total allocation equals, but never exceeds, the two-step limit. Each
  confirmation and later release is logged; there are no reductions or alarms.
- **Transitions:** normal M1 request/grant/confirmation path on both
  controllers and M2 T9.

#### S3 — Grid limit reduction and missing zero-power confirmation (A2, E1; P1, P3, P4)

- **Setup:** grid limit is four `POWER_STEP`s; A and B are each allocated two
  steps and both hardware drivers initially respond normally.
- **Inputs:** lower the grid limit to two steps. After both chargers confirm
  reductions from two steps to one, disconnect A. Configure A's hardware not
  to confirm its `SetPower(0)` command.
- **Expected behavior:** the coordinator revokes two steps in its ledger and
  orders both reductions. The confirmations bring the allocation to the new
  limit within `SHED_LIMIT` (P3). A's subsequent zero-power command is not
  confirmed; A enters latched `Fault` and raises an alarm no later than
  `FAULT_TIMEOUT`. Its physical capacity is not reused. P1 holds over the
  whole log.
- **Transitions:** M1 T4, T5, T6 and T8; M2 T12, T14 and T15.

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
- **Transitions:** M1 T1–T7 as applicable; M2 T10, T11, T13 and T15.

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

The tests drive the system from outside, as its users would, and judge it
only by its log. One test runs every scenario file through the test driver,
checks P1 over the log, and has the provided tool,
[`tracecheck`](tracecheck/README.md), compare it with the expected log:

```mermaid
sequenceDiagram
    participant T as AirlockTest
    participant F as scenarios/
    participant R as ScenarioRunner
    participant A as Airlock
    participant C as RunContext
    participant K as tracecheck
    loop each scenario file
        T->>F: read s1_main.txt, s1_main.expected.txt
        T->>R: run(scenario, speed)
        R->>A: start(timing, hardware config, context)
        loop the users, on the test's thread
            R->>A: Press, Pass, to a door's hardware
            A-->>R: Green, Red, Alarm
            A->>C: log every message, with its time
        end
        R->>A: stop()
        C-->>R: the log
        R-->>T: the log
        Note over T: check P1 over the whole log<br/>write the actual log to target/scenarios/
        T->>K: expected log, actual log
        K-->>T: ok, or where they differ
    end
```

| Part | Where | Responsibility |
|---|---|---|
| The scenarios | `scenarios/`, shared by both versions | a scenario file and an expected log for each scenario (section 3.3) |
| The test | `rust/tests/airlock_test.rs`: `every_scenario_file`<br>`java/src/test/java/airlock/AirlockTest.java`: `everyScenarioFile` | runs every scenario file through the test driver; checks P1 over the whole log (`both_doors_open`, `bothDoorsOpen`), since an expected log with gaps cannot; writes the actual log to `target/scenarios/`, and runs `tracecheck` on it; reports which alternative each run of S5 matched |
| The test driver | `rust/tests/scenario_runner/mod.rs`<br>`java/src/test/java/airlock/ScenarioRunner.java` | reads a scenario file into a `Scenario` (users, times, fault); `run(scenario, speed)` starts the airlock with its times divided by `speed` (section 3.4), plays the users on the calling thread, who talk only to the doors' hardware (section 3.2), stops the airlock, and returns the log in the airlock's time |
| The checker | `tracecheck/tracecheck.py`, shared by both versions | compares an actual log with its expected log, in order and within the time bounds, and says where they differ; the same tool for any language (Python 3.8 or later, standard library only) |
| Run every test | in `rust/`: `cargo test` (and `cargo clippy --all-targets`)<br>in `java/`: `mvn test` (compiler warnings are errors) | |

The system is in `src/` (Rust) and `java/src/main/java/airlock/`; the test and
the test driver, in `tests/` and `java/src/test/java/airlock/`. They use the
system only through `Airlock.start`, `stop` and the messages; the system
never uses them (SPEC.md, section 3.4).

A test in any other language does the same: run the scenarios, write the
actual logs (section 3.3), and run `tracecheck` on each. It can also be run by
hand: `python tracecheck/tracecheck.py --dir scenarios rust/target/scenarios`.

### 3.2 The fake environment

The test driver plays the users, on the test's thread; they talk only to the
doors' hardware, a fake that is part of the system (SPEC.md, D3) and moves a
door in `TRAVEL`, unless the scenario makes it stuck.

A scenario describes users, not the system's inputs one by one: each user
arrives at a given time and has a route, the doors they want to go through, in
order. A user presses the button of the next door on their route. When a
door's light turns green, everyone waiting at it, on either side, goes
through together `walk` later. Once through a door, a user presses the next
door's button `cross` later. The users are known only to the scenario: the
system never identifies them, and the log holds only its own events.

A run ends when no user action is still planned and `RESPONSE_LIMIT` + 2 s
has passed since the last press: long enough for that press to be served or
to time out, and always finite, even when users never finish their routes
(S2, S4). The test driver then stops every thread and returns the whole log.

**Limitation: these users never press a button again.** A press while a door
is closing is ignored, so a user who presses then waits for ever (hence S6's
long `cross`); a user who reaches an open door too late (S4) stays put. Real
users would press again.

### 3.3 Scenario files and expected logs

A scenario file (`scenarios/<name>.txt`) has one item per line; text after
`#` is a comment. The parameters hold for the whole run, wherever they are
written. A door's movements are counted from the start of the run, openings
and closings alike: the 1st is its first opening, the 2nd its first closing.

```text
walk = 1000                # users go through 1000 ms after a light turns green (default 1000)
cross = 500                # a user presses the next door's button 500 ms after going through one (default 500)
travel = 1500              # a door takes 1500 ms to move (default TRAVEL, 1000)
stuck = a 2                # the fault: door A's 2nd movement, its first closing, is never confirmed (default none)
user 1 at 0 through a b    # user 1 arrives at 0 ms, and goes through A, then B
```

Its expected log (`scenarios/<name>.expected.txt`) has one line per arrow to
or from a controller, in order, as the log prints it (the arrows between the
users and the hardware are not logged). A line `...` stands for any number of
messages, and a line `or` separates alternatives; without a final `...`,
nothing may follow the last line, so the end of the log is checked too. A
label (`t1:`) names a
line, and a later line may bound its time from it: `after <ms> of t1` (at
least) and `within <ms> of t1` (at most, plus `SLACK`), with the required
time of SPEC.md, section 2.2, named in a comment. The full notation is in
[tracecheck/README.md](tracecheck/README.md).

The messages, and the form each takes in the log, are in SPEC.md, Table 4.
To write an expected log, follow the scenario through the state machines
(SPEC.md, section 3.3): each message a door receives (`In`) is followed by the
outputs of the transition it triggers, in the order the state machine lists
them. A door's `Request` is followed by the interlocker's
`LockOut(Granted(…))` if the token is free, and its `Release` by the next
door's `LockOut(Granted(…))` if one is waiting; the door's own received
`Granted` is left out, as Table 4 explains. S1's expected log, complete, is
the worked example. When only the end of a log matters, start it at the
first message that shows what the scenario is about, as S2 to S4 do.

```text
...                                               # only the end of the log is compared
In(A, Passed)
Out(A, Light(Red))
Out(A, Motor(Close))
t1: Out(A, StartTimer(2000))
In(B, Button)
Out(B, Request)
In(A, Timeout)              after 2000 of t1  within 2000 of t1    # P3: MOVE_TIMEOUT
Out(A, Alarm)
```

A scenario whose expected log has alternatives (S5) runs 10 times, the others
once; `REPEAT=n cargo test` or `REPEAT=n mvn test` runs each n times. The
scenarios run one after the other, so that they do not delay each other's
threads. For each, the test writes the actual log to
`target/scenarios/<name>.actual.txt`, in the format of the expected log with
each message's time as a comment. Never copy an actual log into an expected
log (criterion 2).

### 3.4 Testing on real threads

Everything runs on real threads and the real clock, `speed` times faster than
real time (10). The airlock does not know it (SPEC.md, D9): the run divides
every time by `speed` (the doors' times, given when the airlock starts, the
doors' travel and the users' times) and multiplies the times in the log back,
`StartTimer` durations included, so logs and expected logs are in the
airlock's time. `speed` must divide 1000.

The operating system decides the schedule, and threads are late by up to a
few tens of milliseconds, sometimes more. So:

- Scenarios keep independent events apart, by half a second or more, which
  makes a change of order unlikely, but not impossible. Where several orders
  remain possible, the expected log allows each of them, with `or` or with a
  gap: in S5, a user's press may reach a door just before the other door
  releases the token, or just after.
- A `within` bound allows `SLACK` more than the requirement, since threads
  are late. An `after` bound allows nothing less: a correct timer never fires
  early. That relies on the implementation logging `StartTimer` before it
  sets the deadline, as both versions do.
- The scenarios are the same every time, but their timing is not, so a
  failure may not repeat: run it again (`REPEAT`), and read its actual log.

| Name | Value | Meaning |
|---|---|---|
| `TRAVEL` | 1 000 ms | fake hardware: time a door takes to move, unless the scenario file says otherwise |
| `SLACK` | 500 ms | how late a bounded line may be beyond its bound (`tracecheck --slack`): 50 ms of real time at speed 10, well above the threads' lateness |
