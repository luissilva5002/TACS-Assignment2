# Electric vehicle charging controller: specification

This document specifies the context, requirements and design of the dual-charger EV charging controller. It guides the implementation and timed scenario tests. Requirements and design items have IDs for cross-reference and traceability.


## 1. Context

The system controls two electric vehicle charging bays, A and B. Each bay has a `ChargerController`; a single `PowerCoordinator` manages the power budget shared by both bays. The available grid power is allocated in fixed-size steps. The controllers handle vehicle plug-in and unplug events, request power steps, and apply reductions when instructed by the coordinator.

`ChargerHardware` and `GridHardware` are fake hardware components. Dedicated threads simulate vehicle connection and disconnection, power delivery, and changes to the grid power limit from timed scenario scripts. The controllers and coordinator are active objects: each runs on its own thread and communicates through bounded blocking queues. The power step size, charger limits, and initial grid limit are supplied by hardware or system configuration. Hardware confirms applied setpoints to the relevant charger controller.


## 2. Requirements

### 2.1 Functional requirements

This section describes the charging behaviors. A vehicle is the user of a bay; grid-limit changes are environmental inputs. Power is requested and allocated in fixed-size steps. The coordinator queues requests when capacity is unavailable and initiates reductions when the grid limit falls.

#### Table 1. Users' journeys

| # | Journey |
|---|---|
| J1 | A vehicle plugs into bay A; controller A requests one or more fixed power steps, receives an allocation when the coordinator can provide it, and enables charging at the granted setpoint. |
| J2 | A vehicle plugs into bay B and is served through the same request and allocation process as bay A. |
| J3 | Vehicles are connected to both bays and both controllers request power; the coordinator shares the available budget between them without granting more than the grid limit permits. |
| J4 | A vehicle unplugs; its controller stops drawing the allocated power and informs the coordinator so the released capacity can be made available to a waiting charger. |

#### Table 2. Alternative and exception flows

| # | Flow | What the system does |
|---|---|---|
| A1 | A charger requests a power step but the shared budget cannot currently satisfy it. | The coordinator queues the request in FIFO order and grants it when sufficient capacity becomes available. |
| A2 | The grid power limit decreases while chargers have allocations. | The coordinator commands reductions until allocated power fits the new limit. The reduction target selection is a system policy and must be documented and applied consistently. Capacity from a reduction becomes available after the charger confirms the new setpoint. |
| E1 | A charger fails to apply or confirm a requested power reduction. | If the charger reports failure or does not confirm the change within `FAULT_TIMEOUT`, its controller raises an alarm and enters `Fault`; the unconfirmed reduction is not treated as complete. |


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

Figure 3 shows the runtime communication structure. Each controller, hardware component, and coordinator is an active object with its own thread and bounded inbox. Components exchange messages through those queues; the shared run context is limited to the monotonic clock, event log, and stop flag. Vehicles and grid changes are driven by timed scenario scripts. The vocabulary and log forms below define the message contract used by the test plan and implementation.

```mermaid
flowchart TB
    users((vehicles / scenario driver))
    grid((grid scenario driver))
    hwA["ChargerHardware A (fake, thread)"]
    hwB["ChargerHardware B (fake, thread)"]
    ctrlA["ChargerController A (thread)"]
    ctrlB["ChargerController B (thread)"]
    coord["PowerCoordinator (thread)"]
    users -->|PlugIn, Unplug| hwA
    users -->|PlugIn, Unplug| hwB
    hwA -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlA
    ctrlA -->|SetPower| hwA
    hwB -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlB
    ctrlB -->|SetPower| hwB
    ctrlA -->|RequestPower, Release| coord
    coord -->|Grant, ReducePower| ctrlA
    ctrlB -->|RequestPower, Release| coord
    coord -->|Grant, ReducePower| ctrlB
    grid -->|GridLimitChanged| coord
```
**Figure 3.** *Communication diagram of the two charger controllers, shared power coordinator, fake charger hardware, and scenario-driven vehicle and grid inputs.*

The system event log records each message at the component boundary. External scenario actions are not logged as component messages; their corresponding hardware events are logged when delivered to a controller. The coordinator uses `CoordIn` and `CoordOut` to distinguish its log entries from charger-controller entries. The exact forms below are the forms scenario expected logs use.

#### Table 4. Messages
| Message | From → to | Meaning | Log form |
|---|---|---|---|
| `PlugIn`, `Unplug` | vehicle → charger hardware | Vehicle connects to or disconnects from a bay | External action: not logged; resulting hardware event is logged |
| `Connected`, `Disconnected` | charger hardware → charger controller | Connection sensor reports the vehicle state | `In(A, Connected)`, `In(B, Disconnected)` |
| `RequestPower(step)` | charger controller → coordinator | Request a fixed number of power steps | `Out(A, RequestPower(step))` |
| `Grant(step)` | coordinator → charger controller | Grant the requested power steps | `CoordOut(Grant(A, step))` |
| `SetPower(step)` | charger controller → charger hardware | Apply a charging setpoint; zero means stop delivery | `Out(A, SetPower(step))` |
| `PowerApplied(step)` | charger hardware → charger controller | Confirm the applied setpoint | `In(A, PowerApplied(step))` |
| `Release(step)` | charger controller → coordinator | Return capacity after a confirmed setpoint reduction or confirmed zero-power setpoint | `Out(A, Release(step))` |
| `GridLimitChanged(limit)` | grid hardware → coordinator | Report the new shared grid limit | `CoordIn(GridLimitChanged(limit))` |
| `ReducePower(target)` | coordinator → charger controller | Command a lower charging setpoint | `CoordOut(ReducePower(A, target))` |
| `HardwareFailure` | charger hardware → charger controller | Report a failed setpoint operation | `In(A, HardwareFailure)` |
| `StartTimer(duration)`, `StopTimer` | charger controller → its own timer | Start or cancel the deadline for a hardware confirmation | `Out(A, StartTimer(duration))`, `Out(A, StopTimer)` |
| `Timeout` | controller timer → charger controller | A required hardware confirmation did not arrive before its deadline | `In(A, Timeout)` |
| `Alarm` | charger controller → charger hardware | Signal a detected control/hardware fault | `Out(A, Alarm)` |

`A` and `B` identify charger bays. `step`, `target`, and `limit` are non-negative power quantities in the same unit used by the hardware configuration; `step` is an integer multiple of the configured fixed power increment. `CoordIn`/`CoordOut` entries are logged once by the coordinator. Other entries are logged once by the named charger controller. External plug/unplug actions are represented in the component log by their resulting `Connected` or `Disconnected` event.

The coordinator owns the current grid limit, allocated setpoint for each charger, and FIFO queue of pending requests. It grants a request only when the requested steps fit the remaining budget. A charger returns capacity after a lower setpoint is confirmed, including zero on unplug. When the grid limit falls below the current allocation, the coordinator sends reductions according to the configured reduction policy and reuses that capacity only after confirmation.

**M2: PowerCoordinator**

The state machine below captures the coordinator responsibilities. `limit` is the current grid limit; `allocation[A]` and `allocation[B]` are the granted steps; `queue` contains pending requests in arrival order. `ShedPolicy` is a configured rule for selecting reduction targets when the grid limit drops.

```mermaid
stateDiagram-v2
    direction LR
    state Coordinator {
        state mode <<choice>>
        [*] --> Active
        Active --> Active: T9 RequestPower(d, n) [n fits available budget] / allocation[d] += n, Grant(d, n)
        Active --> Active: T10 RequestPower(d, n) [n does not fit] / enqueue(d, n) at FIFO tail
        Active --> Active: T11 Release(d, n) / allocation[d] -= n, serve eligible FIFO head(s)
        Active --> mode: T12 GridLimitChanged(L) / limit = L
        mode --> Active: [total allocation <= L] / no shedding required
        mode --> Active: [total allocation > L] / send ReducePower per ShedPolicy
    }
```
**Figure 4.** *M2, the power coordinator. T9–T12 cover direct allocation, FIFO waiting, capacity release, and grid-limit changes. A reduction releases capacity only after confirmation from the charger hardware.*

Requests and releases from a charger must be validated against its current allocation; duplicate, stale, or excessive messages must not create extra capacity. A request is granted as a whole when its requested capacity is available; otherwise it remains in the FIFO queue. Each charger has at most one outstanding request at a time.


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
