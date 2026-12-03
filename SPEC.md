# Two-door airlock controller: specification

This document specifies the context, requirements and design of a two-door airlock controller, independently of the programming language. A test plan is provided in [TEST.md](TEST.md). Two implementations are provided in Java and Rust for the same specifications.
To facilitate cross reference and traceability (including from code), every item has an id.


## 1. Context

A room is entered through an airlock with two motorised doors, A and B (Figure 1).

![The airlock seen from above: door A in the outer wall is open, with its light green, and a user walks through; door B, into the room, is closed, with its light red.](airlock.svg)

**Figure 1.** *The airlock seen from above. Door A is open and its light is green; door B is closed and its light is red. Each door slides into the wall, driven by a motor (M).*

Each door has:
- a motor, and "fully open" and "closed" sensors;
- a "passed" sensor: a light beam across the doorway, which reports that someone went through, in either direction, once the beam has been broken and then stayed clear for a short while, so that people walking through together count as one passage;
- a button and a light on each side, the two buttons wired together and the two lights showing the same colour; the light tells the users when to go through: green while the door is fully open, red otherwise;
- a siren, for the alarm, activated in case a door gets stuck.


## 2. Requirements

### 2.1 Functional requirements

This section describes what the airlock does for its users: the journeys they make (user stories), and the alternative and exception flows that can happen in any of them. They say
what happens; section 2.2 says within what limits.

#### Table 1. Users' journeys

| # | Journey |
|---|---|
| J1 | A user goes in: presses door A's button, goes through when its light is green, then presses door B's button and goes through B when its light is green (Figure 2, section 2.3). |
| J2 | A user goes out: the same, through B and then A. |
| J3 | A user changes their mind and comes back out through the door they came in by. |
| J4 | Several users arrive together, at either door: everyone waiting at a door goes through when it opens, in either direction. |

#### Table 2. Alternative and exception flows

| # | Flow | What the airlock does |
|---|---|---|
| A1 | A user is too slow to go through an open door. | The door closes on its own after a while; the user must press again. |
| E1 | A door gets stuck while opening or closing, because it is broken or because something or someone blocks it. | The airlock raises the alarm and keeps the other door closed, so a user may be shut in until help comes. A person in the doorway should rather make a closing door reopen, which needs an obstruction sensor (section 2.4). |


### 2.2 Non-functional requirements: temporal properties

This section defines the safety, bounded-response and fault-detection guarantees
for the EV charging controller. The properties are stated over the event log:
allocation, limit-change, reduction-command, reduction-confirmation and fault
events must carry timestamps from the same monotonic run clock.

#### Timing constants

| Constant | Value | Meaning and justification |
|---|---:|---|
| `ALLOCATION_LIMIT` | 2 s | Maximum time from a continuously eligible request entering the coordinator's FIFO queue to receiving its requested power step. This bounds queue latency while allowing a controller/coordinator hand-off and one scheduling interval in the threaded implementation. |
| `SHED_LIMIT` | 2 s | Maximum time from the coordinator registering a lower grid limit to the affected charger confirming the commanded reduction. This permits one command/actuation/confirmation round trip. |
| `FAULT_TIMEOUT` | 2 s | Maximum time from issuing a power-change command to detecting a missing confirmation or explicit hardware failure and raising the fault/alarm. It is long enough for a normal command round trip and provides a finite failure bound. |

These are real elapsed seconds, measured by the system's monotonic clock. Test
drivers may scale the inputs and fake environment together; the controller
must not use a faster clock. The numerical values are initial system
requirements and should be changed only by revising this specification and
the corresponding timed scenarios together.

#### Table 3. Temporal properties

| # | Kind | Property | Hazard if violated |
|---|---|---|---|
| P1 | safety | At every point in a run, the sum of power steps granted by the coordinator is less than or equal to the current grid power limit. A lower-limit event updates the coordinator's allocation ledger before it processes another grant; it revokes enough allocation immediately, then the charger hardware applies and confirms that reduction within `SHED_LIMIT` as required by P3. Until confirmation, commanded/delivered power may lag the ledger, and P4 handles a failed or missing confirmation. | Grid overload or protective disconnection (severe). |
| P2 | bounded response | A charger with an active, continuously pending request for one power step receives that step within `ALLOCATION_LIMIT`, provided the grid limit leaves enough unallocated capacity, the charger remains connected and eligible, and all components and communications continue to operate. Requests are served FIFO; a request cannot be starved by later requests. If capacity is unavailable, the bound starts only when enough capacity becomes available. | A connected vehicle waits indefinitely despite available capacity (medium). |
| P3 | bounded response | After the coordinator observes a lower grid limit that makes total allocation exceed that limit, it commands sufficient reductions and receives confirmations that bring total allocated power to at most the new limit within `SHED_LIMIT`, assuming connected chargers accept commands and confirm them. During this interval the system issues no grants that increase the excess. | Grid overload persists after a limit reduction (severe). |
| P4 | robustness | For every power-change command, an explicit hardware failure or absence of the expected confirmation is detected and an alarm/fault is raised no later than `FAULT_TIMEOUT` after the command. A confirmation received by the deadline prevents a timeout alarm; once faulted, the affected charger is not treated as having completed the change. | A failed charger is treated as responsive, making the allocation state unsafe or leaving the user unaware (high). |

P1 is a *safety property* over the coordinator's granted-allocation ledger:
no valid trace may contain an allocation above the currently applicable
limit. Physical power may take time to follow that ledger after revocation;
P3 bounds that actuation delay. P2 and P3
are *bounded-liveness properties*: the specified progress must happen within
the named bound under their stated environment assumptions. P4 is a
*robustness property* with a detection deadline. These property IDs are used
for traceability in the state machines and test plan.


### 2.3 Main journey, as the user sees it

```mermaid
sequenceDiagram
    actor U as user
    participant A as door A
    participant B as door B
    U->>A: Press
    Note over A: opens (within RESPONSE_LIMIT = 11 s, P2)
    A->>U: Green
    Note over U,A: the user has MAX_OPEN = 5 s to pass (P4)
    U->>A: Pass
    A->>U: Red
    Note over A: closes
    U->>B: Press
    Note over A,B: B opens only once A is closed (P1)
    B->>U: Green
    U->>B: Pass
    B->>U: Red
    Note over B: closes
```
**Figure 2.** *UML sequence diagram showing the main journey, J1, as the user sees it: the interactions between the user and the airlock, with the properties and times of section 2.2. A user who does not go through within `MAX_OPEN` finds the door closing (P4), and must press again. Section 3.2 adds the interactions inside the airlock. The other journeys use the same four messages.*

### 2.4 Constraints, assumptions and exclusions

Constraints, on the solution:

- Each component runs on its own thread, and they share nothing but bounded
  message queues and the run context: the event log, the clock and the stop
  flag (section 3.4).
- The hardware is faked by threads, behind the same queues that drivers for
  real devices would use.
- The code uses only the standard library of its language, and a test
  framework.

Assumptions:

- Nobody can go through a door that is not fully open. In practice, a person
  could go through a partially open door.

Exclusions:

- A real airlock must not close a door on a person: an obstruction sensor (the same light beam) would stop the door and open it again (E1). This example leaves it out.
- Resetting the airlock after an alarm is not modelled either.   

## 3. Design

### 3.1 Structure

The system structure at runtime is described by a communication diagram (Figure 3): each box is an active object (`name : Class`) with its own thread and inbox, sharing no memory with the others (D1), each line a link between two objects, labelled with the messages that the link carries, with their direction (↓ from the
upper object to the lower one, ↑ the other way). A line is not a queue: each object has a single inbox, one bounded queue that receives the messages of all its links, in the order they arrive, so its thread waits in one place only. The dashed object is the
environment: the users, played by the tests, on the test's thread. The messages are not numbered, as they usually are in a communication diagram: their order is in the sequence diagram of section 3.2, which has the same objects, and in the state machines of section 3.3. 

```mermaid
flowchart TB
    user((user))
    hwA["door A hardware : DoorHardware (fake)"]
    hwB["door B hardware : DoorHardware (fake)"]
    doorA["door A controller : DoorController"]
    doorB["door B controller : DoorController"]
    il["interlocker : Interlocker"]
    user ---|"Press, Pass ↓\n↑ Green, Red, Alarm"| hwA
    user ---|"Press, Pass ↓\n↑ Green, Red, Alarm"| hwB
    hwA ---|"Button, FullyOpen, Closed, Passed ↓\n↑ Motor, Light, Alarm"| doorA
    hwB ---|"Button, FullyOpen, Closed, Passed ↓\n↑ Motor, Light, Alarm"| doorB
    doorA ---|"Request, Release ↓\n↑ Granted"| il
    doorB ---|"Request, Release ↓\n↑ Granted"| il
    classDef env stroke-dasharray: 5 5
    class user env
```
**Figure 3.** *UML communication diagram (adapted) showing the active objects in the system at runtime and the message types exchanged between them, as well as with the users.*

Table 4 lists every message, with how it appears in the event log: the
expected logs of TEST.md are written in this form, with the door's name, `A`
or `B`. The log is written by the door controllers and the interlocker: each
logs the messages it receives (`In`, `LockIn`) and those it sends (`Out`,
`LockOut`). A message between the hardware and a door controller is thus
logged once: as received if it comes from the hardware (`In(A, Button)`), as
sent if it goes to it (`Out(A, Motor(Open))`). A message between a door
controller and the interlocker is logged twice, and the expected logs keep
the sent copy (`Out(A, Request)`, `LockOut(Granted(A))`). Messages between the
users and the hardware are not logged: the log is the controller's view, and
each has a counterpart in it (a press arrives as `Button`, and the lights and
the siren are the controller's commands).

#### Table 4. Messages
| Message | From → to | Meaning | In the log |
|---|---|---|---|
| `Press` | user → door hardware | the user presses the door's button | not logged |
| `Pass` | user → door hardware | the user tries to go through; it happens only if the door is fully open | not logged |
| `Green`, `Red`, `Alarm` | door hardware → user | the door's light turns green or red; its siren sounds | not logged |
| `Button` | door hardware → door controller | a press, passed on | `In(A, Button)` |
| `FullyOpen`, `Closed` | door hardware → door controller | the door's sensors: fully open; closed | `In(A, FullyOpen)`, `In(A, Closed)` |
| `Passed` | door hardware → door controller | the passage sensor: someone went through | `In(A, Passed)` |
| `Motor(Open)`, `Motor(Close)` | door controller → door hardware | start moving the door | `Out(A, Motor(Open))` |
| `Light(Green)`, `Light(Red)` | door controller → door hardware | set the door's light | `Out(A, Light(Green))` |
| `Alarm` | door controller → door hardware | sound the siren | `Out(A, Alarm)` |
| `Request`, `Release` | door controller → interlocker | ask for the token; give it back | `Out(A, Request)`, `Out(A, Release)` |
| `Granted` | interlocker → door controller | the door now holds the token | `LockOut(Granted(A))` |
| `StartTimer(ms)`, `StopTimer` | door controller → itself | set its timer to `ms` from now, replacing any running one; stop it | `Out(A, StartTimer(2000))`, `Out(A, StopTimer)` |
| `Timeout` | the door's timer → door controller | the timer has run out | `In(A, Timeout)` |

The two door controllers and the interlocker make the controller. The shared resource is the right to open a door, a token
held by the interlocker, with a FIFO queue of the doors waiting for it (D2). With each door's hardware, they make up the
system; only the users are outside it, and they talk only to the hardware, as
in section 2.3: they press the button and go through, and see the light. The
hardware passes a press on to its controller as `Button`.

The doors and the interlocker use the token through a protocol: the
interlocker grants it to one door at a time, a door opens only while it holds
it, and it releases it only once confirmed closed (D2). This protocol is what
makes P1 hold; the main scenario (section 3.2) and the state machines (section
3.3) specify it in full, and the tests check that the implementation follows
it (TEST.md, criterion 3).

Each door's hardware is part of the system (D3). Here it is a fake: one thread per door, standing for both the
driver and the physical door. Real drivers
would replace it behind the same channels, and nothing else would change. 



### 3.2 Main scenario with internal interactions (S1)

For this first EV version, S1 is a normal charging session on charger A: a
vehicle connects, A requests one power step, the coordinator grants it because
the grid budget permits it, the hardware confirms that the setpoint is
applied, and the vehicle disconnects after charging. Charger B remains idle.
This makes explicit the working assumption needed until the EV scenario is
defined in `TEST.md`. `RequestPower(step)`, `Grant(step)`, `SetPower(step)`,
`PowerApplied(step)` and `Release(step)` are descriptive message names for the
interactions; the final vocabulary and log spellings must be fixed in the
messages table and test plan.

```mermaid
sequenceDiagram
    actor U as user / vehicle owner
    participant HA as charger A hardware
    participant A as ChargerController A
    participant I as PowerCoordinator
    participant B as ChargerController B
    participant HB as charger B hardware
    participant G as GridHardware

    Note over G,I: Available limit permits at least one power step
    G->>I: GridLimitChanged(limit)
    U->>HA: PlugIn
    HA->>A: Connected
    A->>I: RequestPower(step)
    I-->>A: Grant(step)
    A->>HA: SetPower(step)
    HA-->>A: PowerApplied(step)
    Note over U,HA: Vehicle charges at the confirmed setpoint
    U->>HA: Unplug
    HA->>A: Disconnected
    A->>HA: SetPower(0)
    HA-->>A: PowerApplied(0)
    A->>I: Release(step)
    Note over B,HB: No connection or request in S1
```

**Figure 4.** *Main EV charging scenario S1, showing the user, both charger
controllers and their hardware, the power coordinator, and the grid hardware.
The scenario assumes sufficient grid capacity and a successful hardware
confirmation. The exact message names and the ordering of release versus
zero-power confirmation are provisional until the EV state machine and test
plan define them.*

### 3.3 State machines

The state machines define each controller's decisions. A decision function
maps its current state and one input to a next state and actions; it performs
no I/O, threading or clock reads. The component thread executes those actions.

**M1: ChargerController**

`Charging` includes the interval in which a granted setpoint is awaiting
hardware confirmation. `Reducing` includes an outstanding lower setpoint or
zero-power command. The controller starts `FAULT_TIMEOUT` with each setpoint
command, stops it on a matching confirmation, and releases a power step only
after zero power is confirmed. These event names and meanings are the initial
message protocol for this model.

```mermaid
stateDiagram-v2
    direction LR
    [*] --> Idle
    Idle --> WaitingPower: T1 Connected / RequestPower(step)
    WaitingPower --> Charging: T2 Grant(step) / SetPower(step), StartTimer(FAULT_TIMEOUT)
    Charging --> Charging: T3 PowerApplied(step) / StopTimer
    Charging --> Reducing: T4 ReducePower(target) [0 < target < current] / SetPower(target), StartTimer(FAULT_TIMEOUT)
    Reducing --> Charging: T5 PowerApplied(target) [target > 0] / StopTimer
    Charging --> Reducing: T6 Disconnected / SetPower(0), StartTimer(FAULT_TIMEOUT)
    Reducing --> Idle: T7 PowerApplied(0) [unplugged] / StopTimer, Release(step)
    WaitingPower --> Fault: T8 HardwareFailure / Alarm
    Charging --> Fault: T8 Timeout or HardwareFailure / Alarm
    Reducing --> Fault: T8 Timeout or HardwareFailure / Alarm
    Fault --> Fault: all inputs ignored (latched)
```

**Figure 5.** *M1, the EV charger controller. T1–T8 identify its transitions.
`Fault` is latched. A timeout or hardware failure raises the alarm; the
controller does not release power as though an unconfirmed command succeeded.*

Events without a transition are ignored. In `Idle`, ignore `Grant`,
`PowerApplied`, `ReducePower`, `Disconnected`, `Timeout`, `HardwareFailure`
and duplicate `Connected`. In `WaitingPower`, ignore duplicate `Connected`,
`PowerApplied`, `ReducePower` and `Timeout`; the initial protocol assumes a
charger remains connected while queued, so `Disconnected` is also ignored.
In `Charging`, ignore `Grant`, duplicate `Connected`, stale confirmations
for a different setpoint and unsolicited `PowerApplied(0)`. In `Reducing`,
ignore `Grant`, `Connected`, further `ReducePower` commands while one is
outstanding, and stale confirmations for a different target. In `Fault`,
ignore every input; reset is outside this model.

**M2: Interlocker**

```mermaid
stateDiagram-v2
    direction LR
    state Interlocker {
        state next <<choice>>
        [*] --> Free
        Free --> Held: T9 Request(d) / holder = d, Granted(d)
        Held --> Held: T10 Request(d) [d ≠ holder, d not in queue] / add d at the end of queue
        Held --> next: Release(d) [d = holder]
        next --> Free: T11 [queue empty]
        next --> Held: T12 [queue not empty] / holder = take first of queue, Granted(holder)
    }
```
**Figure 6.** *UML state machine diagram M2, of the interlocker: the token is free, or held by one door, with a FIFO queue of the doors waiting for it (D2). Its transitions are T9 to T12; a release (T11 or T12) goes through a choice, on whether a door is waiting.*

Variables: `holder`, the door that has the token (in the code it is part of the
state, `Held(holder)`), and `queue`, the waiting doors in FIFO order, empty
when `Free`. A `Request` from the holder or from a door already in the queue,
and a `Release` from a door that is not the holder, are ignored. Correct doors
never send these (a door asks again only after releasing), but the
interlocker does not rely on it: a door queued twice would be granted the
token again without asking, ignore it, and keep it for ever.

### 3.4 Implementation modules and dependencies


Each implementation module is a class in Java and a file in Rust, with the same name (`DoorController` in
`DoorController.java`, `door_controller.rs` in Rust); so are the functions
(`onInput` in Java, `on_input` in Rust).

A dashed arrow means "uses" (Figure 7). These are the modules of the system; the test driver,
which uses `Airlock` from outside, is in TEST.md, section 3.1.

```mermaid
flowchart TB
    subgraph modules [" "]
        airlock["Airlock"]
        door["DoorController"]
        il["Interlocker"]
        hw["DoorHardware"]
        ctx["RunContext"]
        airlock -.-> door
        airlock -.-> il
        airlock -.-> hw
        door -.-> ctx
        il -.-> ctx
        hw -.-> ctx
    end
    msg["Messages"]
    modules -.-> msg
```
**Figure 7.** *UML-style dependency diagram of the modules of the system (classes in Java, files in Rust): a dashed arrow means "uses", as a UML dependency (Mermaid draws its head filled, where UML draws it open). Every module in the box uses `Messages`, the vocabulary they share.*


#### Table 5. Implementation modules
| Module | Responsibility | Exposes |
|---|---|---|
| `Airlock` | starts the system: creates the queues between the five components, starts their threads, and stops them; knows nothing of the users. The queues are the components' only link: bounded and blocking, and safe for many threads (Java `ArrayBlockingQueue`, Rust `sync_channel`) | `start(timing, hardware config, context)`; its inputs and outputs for the users, the doors' hardware inboxes (`Press`, `Pass`) and the lights and sirens; `stop()` |
| `DoorController` | one door's controller: the state machine of section 3.3 and its own timer (D5); its state belongs to its thread | the required times `MAX_OPEN`, `MOVE_TIMEOUT`, `RESPONSE_LIMIT`; `Timing`, with `Timing.SPEC` (D9); `State`; the decision function `onInput` (D4); `run`, the door's thread |
| `Interlocker` | the token and the FIFO queue of waiting doors (D2); its state belongs to its thread | `State`; the decision function `onInput`; `run`, its thread |
| `DoorHardware` | fake driver of one door's button, motor, sensors, light, siren and passage sensor; passes a press on as `Button`; makes a door stuck when the scenario says so (D3) | `TRAVEL`; `Fault`; `Config` (travel and fault); `run`, its thread |
| `RunContext` | what the threads of one run share, and helpers for queues and threads. The event log is under a lock (`synchronized` in Java, a `Mutex` in Rust), with the time read inside it, so the log is in time order (the order in which events were logged, which for each message puts its cause first: a message is logged before it is sent and after it is received); the clock's start never changes; the stop flag is an atomic boolean, set by `Airlock.stop` and read by every thread at least every `POLL`. It lives as long as the last thread (in Rust, in an `Arc`) | `now`, `log`, `stop`, `stopped`, `run` (the finished log, `Run`); `send`; `POLL`, `QUEUE`; Java: `queue`, `receive`, `join`; Rust: `spawn`, `join` |
| `Messages` | the shared vocabulary: every message of section 3.1, and the log entry; immutable data, with no behaviour; depends on nothing | `Door`, `Motion`, `Light`; the messages `DoorIn`, `DoorOut`, `HardwareIn`, `LockIn`, `LockOut` (Java: `Granted`), `Signal`; the log entry `Entry` |

Apart from the queues and the `RunContext`, nothing is shared between threads
(D1). Each component's `run` is its thread, started by `Airlock.start` and
ended by `Airlock.stop`. Every message, internal ones included, is logged with
its time in the `RunContext` (D8), and the doors are given their times when
the airlock starts (D9).

### 3.5 Summary of design decisions

#### Table 6. Summary of design decisions and their rationale
| # | Decision | Rationale | Serves |
|---|---|---|---|
| D1 | The airlock controller is implemented by active objects (two door controllers and an interlocker), each with its own thread and inbox; they share no memory and only exchange messages. | no data races; each component can be understood and reviewed alone | P1 to P3 |
| D2 | The right to open is a token held by the interlocker, with a FIFO queue of waiting doors; a door releases it only once closed.  | P1, as long as every door follows the protocol (section 3.1); first come, first served bounds the wait (P2); no data races | P1, P2 |
| D3 | Each door's hardware is a component of the system, and the users talk only to it. | the boundary is what a user does and sees (section 2.3); real drivers replace the fake with no other change | P1 to P3 |
| D4 | Each component decides responses in a function with no I/O, threads or clock; its thread does what was decided. | the decisions can be reviewed against the state machines line by line | all |
| D5 | Each door keeps one timer, a deadline that its own thread checks; starting a timer replaces the previous one. | no timer thread, and no late timeout from an old timer | P3, P4 |
| D6 | Messages with no transition are ignored. | many arrive in normal operation, because of timing (e.g., a press while the door is busy); abnormal ones due to internal errors can be checked in the logs | P1, P3 |
| D7 | `Fault` is latched, and keeps the token. | safety before service: the other door stays closed until the airlock is reset | P1 |
| D8 | All messages are logged with their time, including internal ones. | the tests can check the whole system, the protocol between components included | all |
| D9 | The doors' times are parameters, given when the airlock starts; the controller uses only the real clock.  | the tests run faster by giving shorter times; the times can be calibrated without changing the code | P2 to P4 |
