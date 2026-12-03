# Two-door airlock controller: specification

This document specifies the context, requirements and design of a two-door airlock controller, independently of the programming language. A test plan is provided in [TEST.md](TEST.md). Two implementations are provided in Java and Rust for the same specifications.
To facilitate cross reference and traceability (including from code), every item has an id.


## 1. Context

A shared electrical connection supplies two charging points, A and B. A `PowerCoordinator` allocates power steps under the current grid limit, and each point applies its assigned setpoint to a connected vehicle (Figure 1).

```mermaid
flowchart LR
    Grid[Grid supply] -->|available power limit| Coordinator[PowerCoordinator]
    Coordinator -->|setpoint A| ChargerA[Charger A]
    Coordinator -->|setpoint B| ChargerB[Charger B]
    ChargerA -->|delivered power| VehicleA[Vehicle A]
    ChargerB -->|delivered power| VehicleB[Vehicle B]
    GridHardware[GridHardware] -. reports limit .-> Coordinator
```
**Figure 1.** *Conceptual view of the EV charging system: two charging points share one grid limit, managed by the coordinator.*


## 2. Requirements

### 2.1 Functional requirements

This section describes what the airlock does for its users: the journeys they make (user stories), and the alternative and exception flows that can happen in any of them. They say
what happens; section 2.2 says within what limits.

#### Table 1. Users' journeys

| # | Journey |
|---|---|
| J1 | A vehicle connects to a charger, requests power, receives an allocation when capacity is available, charges at the confirmed setpoint, then disconnects (Figure 2, section 2.3). |
| J2 | A second connected vehicle requests power while the first is charging; it receives a step when the coordinator has available capacity. |
| J3 | A connected vehicle remains waiting while capacity is unavailable, then receives a step when another charger releases capacity or the grid limit rises. |
| J4 | Vehicles connect to either charger, and both are served according to the coordinator's allocation and FIFO rules. |

#### Table 2. Alternative and exception flows

| # | Flow | What the system does |
|---|---|---|
| A1 | A charger is waiting because the available budget is exhausted. | The coordinator queues the request FIFO and grants a step when sufficient capacity becomes available. |
| A2 | The grid limit decreases while chargers are active. | The coordinator updates its allocation ledger and commands sufficient power reductions; chargers confirm the new setpoints within `SHED_LIMIT`. |
| E1 | A charger fails or does not confirm a power change. | The controller raises an alarm within `FAULT_TIMEOUT`; the system does not reuse unconfirmed physical capacity. |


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
    actor U as user / vehicle owner
    participant H as charger hardware A
    participant C as ChargerController A
    participant P as PowerCoordinator
    U->>H: PlugIn
    H->>C: Connected
    C->>P: RequestPower(step)
    P-->>C: Grant(step) (within ALLOCATION_LIMIT when eligible capacity is available, P2)
    C->>H: SetPower(step)
    H-->>C: PowerApplied(step)
    Note over U,H: Vehicle charges at the confirmed setpoint
    U->>H: Unplug
    H->>C: Disconnected
    C->>H: SetPower(0)
    H-->>C: PowerApplied(0)
    C->>P: Release(step)
```
**Figure 2.** *User-facing sequence for a normal EV charging session (J1):
connect, wait for an allocation, charge at the confirmed setpoint, and
disconnect. Section 3.2 expands this flow to include both chargers and grid
hardware.*

### 2.4 Constraints, assumptions and exclusions

The following constraints, assumptions and exclusions define the EV model's
boundary.

**Constraints**

- **C1 — Fixed system size:** the system has two charging points, A and B, one
  `ChargerController` per point, and one `PowerCoordinator` for the shared
  grid limit.
- **C2 — Message-only component communication:** each active component owns
  its state and thread. Components communicate through bounded queues; the
  only shared run data is the clock, event log and stop flag in `RunContext`.
- **C3 — Hardware boundary:** users interact with charger hardware. Charger
  controllers interact with `ChargerHardware`; grid-limit changes enter via
  `GridHardware`. The fake hardware is replaceable by drivers behind the same
  message boundary.
- **C4 — Discrete power:** the coordinator grants and accounts for power in
  fixed-size steps. A grant must fit within the available grid budget. A
  lower limit may revoke an allocation in the coordinator's ledger
  immediately; the associated physical capacity is reusable only after the
  hardware confirms the reduced setpoint.
- **C5 — Implementation libraries:** the Java implementation uses Java 21+
  and the standard library, plus the test framework.

**Assumptions**

- **AS1 — Stable pending demand:** to apply P2, a charger stays connected and
  continuously eligible while waiting; the grid eventually has enough free
  capacity for its requested step, and components and queues continue to
  operate.
- **AS2 — Honest confirmations:** functioning hardware confirms a setpoint
  only after applying it. A missing confirmation or explicit failure is
  treated according to P4.
- **AS3 — Observable grid limit:** `GridHardware` reports each limit change
  once to the coordinator, in order. The coordinator updates its allocation
  ledger before processing another grant.
- **AS4 — Allocation versus delivered power:** P1 constrains the coordinator's
  granted-allocation ledger. Physical power may lag a revocation while the
  hardware changes its setpoint; P3 bounds that delay.

**Exclusions**

- **X1 — Charging physics:** battery state of charge, vehicle-side charging
  curves, energy metering and billing are not modelled; a charger applies the
  requested discrete setpoint or reports failure.
- **X2 — Additional faults:** only explicit hardware failure and missing
  power-change confirmation are modelled. Lost/duplicated messages, sensor
  drift, inaccurate metering and arbitrary communication delays are excluded.
- **X3 — Recovery:** automatic retry, fault reset, service/maintenance and
  recovery to normal charging after `Fault` are outside the model.
- **X4 — General deployment:** more than two chargers, variable step sizes,
  phase balancing and other grid constraints are outside this assignment.

## 3. Design

### 3.1 Structure

The system structure at runtime is described by a communication diagram (Figure 3): each box is an active object (`name : Class`) with its own thread and inbox, sharing no memory with the others (D1), each line a link between two objects, labelled with the messages that the link carries, with their direction (↓ from the
upper object to the lower one, ↑ the other way). A line is not a queue: each object has a single inbox, one bounded queue that receives the messages of all its links, in the order they arrive, so its thread waits in one place only. The dashed object is the
environment: the users, played by the tests, on the test's thread. The messages are not numbered, as they usually are in a communication diagram: their order is in the sequence diagram of section 3.2, which has the same objects, and in the state machines of section 3.3. 

```mermaid
flowchart TB
    user((user / vehicle owner))
    grid["GridHardware (fake)"]
    hwA["ChargerHardware A (fake)"]
    hwB["ChargerHardware B (fake)"]
    ctrlA["ChargerController A"]
    ctrlB["ChargerController B"]
    pc["PowerCoordinator"]
    user -->|PlugIn, Unplug| hwA
    user -->|PlugIn, Unplug| hwB
    hwA -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlA
    ctrlA -->|SetPower, Alarm| hwA
    hwB -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlB
    ctrlB -->|SetPower, Alarm| hwB
    ctrlA -->|RequestPower, Release| pc
    pc -->|Grant, ReducePower| ctrlA
    ctrlB -->|RequestPower, Release| pc
    pc -->|Grant, ReducePower| ctrlB
    grid -->|GridLimitChanged| pc
    classDef env stroke-dasharray: 5 5
    class user env
```
**Figure 3.** *EV component communication: the two charger controllers and
the coordinator own the control decisions; fake hardware reports physical
events and applies setpoints.*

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

**M2: PowerCoordinator**

```mermaid
stateDiagram-v2
    direction LR
    [*] --> Managing
    Managing --> Managing: T9 RequestPower(d, step) [available >= step] / allocate, Grant(d, step)
    Managing --> Waiting: T10 RequestPower(d, step) [available < step] / enqueue FIFO
    Waiting --> Managing: T11 CapacityAvailable [head request fits] / dequeue head, allocate, Grant
    Managing --> Shedding: T12 GridLimitChanged(lower) [allocated > lower] / update limit and ledger, send ReducePower
    Waiting --> Shedding: T13 GridLimitChanged(lower) [allocated > lower] / update limit and ledger, send ReducePower
    Shedding --> Shedding: T14 ReductionConfirmed [allocated > limit] / record confirmation, continue shedding
    Shedding --> Managing: T15 ReductionConfirmed [allocated <= limit and queue empty] / finish shedding
    Shedding --> Waiting: T15 ReductionConfirmed [allocated <= limit and queue nonempty] / finish shedding
```
**Figure 6.** *M2, the EV power coordinator. It grants fixed power steps
while capacity is available, queues unsatisfied requests FIFO, and enters
`Shedding` after a lower grid limit requires active chargers to reduce power.*

The coordinator owns `limit`, the granted-allocation ledger, the physical
capacity reserved for pending reductions, and `queue`, the FIFO list of
chargers waiting for a step. `available` is the capacity eligible for a new
grant after accounting for the current limit and reserved physical capacity.
Duplicate requests from a charger already allocated or queued, releases for
unknown allocations, and reduction confirmations that do not match an
outstanding command are ignored. Grid-limit changes are processed before any
subsequent grant so the ledger continues to satisfy P1.

### 3.4 Implementation modules and dependencies


Each implementation module is a class in Java and a file in Rust, with the same name (`DoorController` in
`DoorController.java`, `door_controller.rs` in Rust); so are the functions
(`onInput` in Java, `on_input` in Rust).

A dashed arrow means "uses" (Figure 7). `ChargingSystem` creates the active
components, their bounded queues and the run context; scenario drivers use the
system through its hardware interfaces.

```mermaid
flowchart TB
    subgraph modules [" "]
        system["ChargingSystem"]
        ctrlA["ChargerController A"]
        ctrlB["ChargerController B"]
        coordinator["PowerCoordinator"]
        chargerHw["ChargerHardware A/B"]
        gridHw["GridHardware"]
        ctx["RunContext"]
        system -.-> ctrlA
        system -.-> ctrlB
        system -.-> coordinator
        system -.-> chargerHw
        system -.-> gridHw
        system -.-> ctx
        ctrlA -.-> ctx
        ctrlB -.-> ctx
        coordinator -.-> ctx
        chargerHw -.-> ctx
        gridHw -.-> ctx
    end
    msg["Messages"]
    ctrlA -.-> msg
    ctrlB -.-> msg
    coordinator -.-> msg
    chargerHw -.-> msg
    gridHw -.-> msg
```
**Figure 7.** *EV module dependencies. `ChargingSystem` creates and starts
the controllers, coordinator and fake hardware. Components use the run context
for the clock, event log and stop flag, and share immutable message types.*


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
| D1 | Each charger controller and the power coordinator is an active object with its own thread, inbox and private state; components communicate only by messages. | Prevents shared-state races and lets each decision machine be reviewed independently. | P1–P4 |
| D2 | `PowerCoordinator` owns the grid limit, granted-allocation ledger and FIFO queue of eligible chargers waiting for a step. | A single owner serializes grants and limit changes; FIFO service prevents later requests from overtaking earlier eligible requests. | P1, P2 |
| D3 | Each charger has one `ChargerHardware` fake; `GridHardware` reports limit changes. Users and test scenarios interact with hardware interfaces, not controller state. | Keeps the environment outside controller decisions and allows fake drivers to be replaced behind the same messages. | P2–P4 |
| D4 | Each component's decision function is pure: it maps state and input to state and actions without I/O, threads or clock reads. Its thread executes the actions. | Makes behavior reviewable transition by transition against M1 and M2. | P1–P4 |
| D5 | Each charger controller uses one local deadline for the outstanding power-change confirmation; a new command replaces the deadline, and a matching confirmation stops it. | Detects missing confirmations within `FAULT_TIMEOUT` without timer threads or stale timeout messages. | P3, P4 |
| D6 | An input with no transition in the component's current state is ignored and remains visible in the event log. | Makes duplicate, late and out-of-order events harmless to state while retaining evidence for diagnosis. | P1, P4 |
| D7 | `Fault` is latched. The coordinator does not treat an unconfirmed physical reduction as applied, and the charger does not make the corresponding physical capacity reusable as if zero power had been confirmed. | Avoids unsafe reallocation after a failed change; recovery requires service/reset, which is outside the model. | P1, P3, P4 |
| D8 | Every message sent or received by a controller/coordinator is logged with a monotonic timestamp; user-to-hardware actions are represented by their resulting hardware messages. | Enables scenario logs to check timing, protocol order and allocation behavior. | P1–P4 |
| D9 | `ALLOCATION_LIMIT`, `SHED_LIMIT` and `FAULT_TIMEOUT` are start-time parameters. Controllers use the real monotonic clock; tests scale the parameters and fake hardware together. | Keeps time policy out of component logic and lets tests run faster without changing event ordering or logged system time. | P2–P4 |
| D10 | A grid-limit reduction is processed atomically by the coordinator: it updates the ledger and revokes sufficient allocation before considering another grant, then commands the affected charger hardware to reduce power. | Preserves P1 in the allocation ledger while P3 bounds the physical setpoint response. | P1, P3 |
| D11 | A reduction updates the allocation ledger immediately when required by a lower grid limit, but the coordinator reserves the corresponding physical capacity until the charger confirms the reduced setpoint (zero for a full release). | Prevents the grid-limit ledger from exceeding the new limit without granting the same physical capacity to another charger before the reduction is applied. | P1–P3 |
