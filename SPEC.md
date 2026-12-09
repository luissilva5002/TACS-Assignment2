# Electric vehicle charging controller: specification

This document specifies the context, requirements and design of the dual-charger EV charging controller. It guides the implementation and timed scenario tests. Requirements and design items have IDs for cross-reference and traceability.


## 1. Context

A shared electrical connection supplies two electric-vehicle charging points, A and B. Each point has a connection sensor that reports plug-in and unplug events and a controllable power actuator that applies a discrete charging setpoint and confirms the result. A single `PowerCoordinator` owns the shared grid-power budget, allocates it in fixed-size `POWER_STEP` units, and orders reductions when the reported grid limit falls (Figure 1). The users are vehicle owners, represented in tests by a scenario driver that interacts with the charger hardware; users do not call controller or coordinator logic directly.

```mermaid
flowchart LR
    Grid[Grid supply] -->|available power limit| Coordinator[PowerCoordinator]
    Coordinator -->|Grant / ReducePower| ControllerA[ChargerController A]
    Coordinator -->|Grant / ReducePower| ControllerB[ChargerController B]
    VehicleA[Vehicle A] -->|plug / unplug| SensorA[Connection sensor A]
    VehicleB[Vehicle B] -->|plug / unplug| SensorB[Connection sensor B]
    SensorA -->|Connected / Disconnected| ControllerA
    SensorB -->|Connected / Disconnected| ControllerB
    ControllerA -->|SetPower| ActuatorA[Power actuator A]
    ControllerB -->|SetPower| ActuatorB[Power actuator B]
    ActuatorA -->|confirmed delivery| VehicleA
    ActuatorB -->|confirmed delivery| VehicleB
    GridHardware[GridHardware] -. reports limit .-> Coordinator
```
**Figure 1.** *Conceptual view of the EV charging system: two charging points share one grid limit, managed by the coordinator.*
The system controls exactly two charging bays, A and B. Each bay has one `ChargerController`, one connection sensor, and one power actuator represented by its `ChargerHardware`; both controllers request and release capacity through one `PowerCoordinator`. The coordinator is the sole owner of the current grid limit, the logical allocation ledger, the physical capacity reserved during outstanding reductions, and the FIFO queue of pending requests. `GridHardware` reports changes to the available grid limit. A charger requests a configured positive number of fixed `POWER_STEP` units on connection; when the coordinator grants them, the controller commands the actuator and waits for confirmation before considering the setpoint active. On disconnection it commands zero, waits for confirmation, then releases the remaining allocation. If the limit drops, the coordinator immediately revises its logical ledger and sends reductions; it does not reuse the physical capacity released by a reduction until the charger confirms it.

`ChargerHardware` and `GridHardware` are fake hardware components. Dedicated threads simulate plug-in/unplug sensor reports, setpoint actuation and confirmation, and grid-limit changes from timed scenario scripts. The controllers, coordinator, and each fake hardware component are active objects: each runs on its own thread and has one bounded inbox receiving all of its messages. `ChargingSystem.start` creates and connects those inboxes and starts all component threads. The `POWER_STEP`, each bay's requested number of steps, and the initial grid limit are supplied as start-time configuration. Hardware confirms applied setpoints to the relevant charger controller; confirmation of a coordinator-ordered reduction is then forwarded to the coordinator.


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
| A2 | The grid power limit decreases while chargers have allocations. | The coordinator immediately revises its logical allocation ledger to fit the new limit, then commands physical setpoint reductions. Capacity from a reduction becomes available after the charger confirms the new setpoint. The target selection policy is deterministic and documented in M2. |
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
| P3 | bounded response | After the coordinator observes a lower grid limit, it commands sufficient physical setpoint reductions and receives confirmations for all required changes within `SHED_LIMIT`, assuming affected chargers accept commands and confirm them; the resulting delivered power is at most the new limit and agrees with the revised allocation ledger. During this interval the system issues no grants that increase the excess. | Grid overload persists after a limit reduction (severe). |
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

Figure 3 shows the runtime communication structure. Each controller, hardware component, and coordinator is an active object with its own thread and bounded inbox. Components exchange messages through those queues; the shared run context is limited to the monotonic clock, event log, and stop flag. Vehicles and grid changes are driven by timed scenario scripts. The vocabulary and log forms below define the message contract used by the test plan and implementation.

```mermaid
flowchart TB
    users((Vehicles / scenario driver))
    subgraph system[Charging system — one thread and one bounded inbox per active object]
      grid["GridHardware thread<br/>inbox: GridInput"]
      hwA["ChargerHardware A thread<br/>inbox: ChargerInput(A)"]
      hwB["ChargerHardware B thread<br/>inbox: ChargerInput(B)"]
      ctrlA["ChargerController A thread<br/>inbox: ControllerInput(A)"]
      ctrlB["ChargerController B thread<br/>inbox: ControllerInput(B)"]
      coord["PowerCoordinator thread<br/>inbox: CoordinatorInput"]
      ctx[(RunContext: clock, event log, stop flag)]
    end
    start[ChargingSystem.start: create queues and start threads]
    start -. initializes .-> grid
    start -. initializes .-> hwA
    start -. initializes .-> hwB
    start -. initializes .-> ctrlA
    start -. initializes .-> ctrlB
    start -. initializes .-> coord
    users -->|PlugIn, Unplug| hwA
    users -->|PlugIn, Unplug| hwB
    users -->|GridLimit setting| grid
    hwA -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlA
    ctrlA -->|SetPower, Alarm| hwA
    hwB -->|Connected, Disconnected, PowerApplied, HardwareFailure| ctrlB
    ctrlB -->|SetPower, Alarm| hwB
    ctrlA -->|RequestPower, Release, ReductionConfirmed, ChargerFaulted| coord
    coord -->|Grant, ReducePower| ctrlA
    ctrlB -->|RequestPower, Release, ReductionConfirmed, ChargerFaulted| coord
    coord -->|Grant, ReducePower| ctrlB
    grid -->|GridLimitChanged| coord
    grid -.-> ctx
    hwA -.-> ctx
    hwB -.-> ctx
    ctrlA -.-> ctx
    ctrlB -.-> ctx
    coord -.-> ctx
```
**Figure 3.** *Runtime communication between the scenario-driven vehicle and
grid inputs, fake hardware threads, charger-controller threads, and the shared
power-coordinator thread. Controllers issue setpoint commands and alarms;
hardware reports physical events and applies setpoints.*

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
| `Release(step)` | charger controller → coordinator | Return its remaining allocation after a zero-power setpoint is confirmed on unplug | `Out(A, Release(step))` |
| `ReductionConfirmed(from, to)` | charger controller → coordinator | Confirm that a coordinator-ordered lower setpoint has been physically applied | `Out(A, ReductionConfirmed(from, to))` |
| `GridLimitChanged(limit)` | grid hardware → coordinator | Report the new shared grid limit | `CoordIn(GridLimitChanged(limit))` |
| `ReducePower(target)` | coordinator → charger controller | Command a lower charging setpoint | `CoordOut(ReducePower(A, target))` |
| `HardwareFailure` | charger hardware → charger controller | Report a failed setpoint operation | `In(A, HardwareFailure)` |
| `ChargerFaulted` | charger controller → coordinator | Mark a bay unavailable after a failed or unconfirmed power change; retain any physical capacity reservation | `Out(A, ChargerFaulted)` |
| `StartTimer(duration)`, `StopTimer` | charger controller → its own timer | Start or cancel the deadline for a hardware confirmation | `Out(A, StartTimer(duration))`, `Out(A, StopTimer)` |
| `Timeout` | controller timer → charger controller | A required hardware confirmation did not arrive before its deadline | `In(A, Timeout)` |
| `Alarm` | charger controller → charger hardware | Signal a detected control/hardware fault | `Out(A, Alarm)` |

`A` and `B` identify charger bays. All power quantities in messages are integer counts of the configured `POWER_STEP`; zero is allowed only for a setpoint/target or a new grid limit. `CoordIn`/`CoordOut` entries are logged once by the coordinator. Other entries are logged once by the named charger controller. External plug/unplug actions are represented in the component log by their resulting `Connected` or `Disconnected` event. A `ReductionConfirmed(from, to)` is sent only after a matching `PowerApplied(to)`; the controller also stops the relevant confirmation timer. A release is sent only after `PowerApplied(0)`.

The coordinator owns the current grid limit, allocated setpoint for each charger, the physical capacity reserved for unconfirmed reductions, and the FIFO queue of pending requests. It grants a request only when its whole requested quantity fits both the logical limit and unreserved physical capacity. FIFO is strict: if the head request does not fit, later requests are not bypassed. A normal release returns the current logical allocation only after zero is confirmed. On a limit decrease, the coordinator first lowers its allocation ledger enough to satisfy the new limit, then commands the physical changes; capacity reserved for those outstanding changes cannot be granted until confirmation. For deterministic shedding it reduces positive allocations one step at a time in round-robin order A then B, repeating while necessary, then sends one command per affected charger to its resulting target. If a target changes while that charger's command is outstanding, the coordinator sends a follow-up command after confirmation. A failed/missing confirmation marks that charger unavailable and leaves its capacity reserved.

**M2: PowerCoordinator**

The state machine below captures the coordinator responsibilities. `limit` is the current grid limit; `allocation[A]` and `allocation[B]` are the granted steps; `queue` contains pending requests in arrival order. The deterministic reduction policy is round-robin, one step at a time, starting with A and then B.

```mermaid
stateDiagram-v2
    direction LR
    [*] --> Managing
    Managing --> Managing: T9 RequestPower(d,n) [head absent and n fits] / allocation[d]+=n; Grant(d,n)
    Managing --> Waiting: T10 RequestPower(d,n) [capacity unavailable or queue nonempty] / enqueue FIFO tail
    Waiting --> Waiting: T10 RequestPower(d,n) / enqueue FIFO tail
    Waiting --> Managing: T11 Release(d,n) [valid n=allocation[d], zero confirmed; serving FIFO heads empties queue] / allocation[d]=0; serve FIFO heads that fit
    Waiting --> Waiting: T11 Release(d,n) [valid release; FIFO remains after serving every head that fits] / subtract allocation; retain strict FIFO order
    Shedding --> Shedding: T11 Release(d,n) [valid release] / subtract allocation; retain any pending reduction reservation
    Managing --> Managing: T11 Release(d,n) [valid release] / subtract allocation; serve FIFO head while it fits
    Shedding --> Shedding: T12 ReductionConfirmed(d,from,to) / free reserved capacity for this command
    Managing --> Shedding: T13 GridLimitChanged(L) [L < limit] / limit=L; lower ledger before next grant; command round-robin reductions
    Waiting --> Shedding: T13 GridLimitChanged(L) [L < limit] / limit=L; lower ledger before next grant; command round-robin reductions
    Shedding --> Shedding: T13 GridLimitChanged(L) [L < limit] / limit=L; revise ledger and reduction targets
    Managing --> Managing: T14 GridLimitChanged(L) [L >= limit] / limit=L; serve FIFO head while it fits
    Waiting --> Managing: T14 GridLimitChanged(L) [L >= limit; queue empty after serving eligible heads] / limit=L; serve FIFO heads that fit
    Waiting --> Waiting: T14 GridLimitChanged(L) [L >= limit; FIFO queue remains] / limit=L; serve FIFO heads that fit
    Shedding --> Shedding: T14 GridLimitChanged(L) [L >= limit] / limit=L; keep outstanding reservations until confirmation
    Shedding --> Shedding: T15 ShedProgress [allocation > limit or reserved capacity remains] / command next round-robin reductions if needed
    Shedding --> Managing: T15 ShedProgress [allocation <= limit and no reservations and queue empty] / finish shedding
    Shedding --> Waiting: T15 ShedProgress [allocation <= limit and no reservations and queue nonempty] / finish shedding; serve FIFO head while it fits
    Shedding --> Shedding: T16 ChargerFaulted(d) / mark unavailable; keep physical reservation; never grant it
    Managing --> Managing: T16 ChargerFaulted(d) / mark unavailable; retain allocation/reservation
    Waiting --> Waiting: T16 ChargerFaulted(d) / mark unavailable; remove its pending request; retain allocation/reservation
```
**Figure 4. M2: PowerCoordinator.** T9–T10 accept and queue requests; T11 releases confirmed capacity; T12 accounts for a confirmed reduction; T13–T14 apply falling and non-falling limits; T15 continues or completes shedding; T16 quarantines a failed bay. `Managing`, `Waiting`, and `Shedding` describe coordinator work, while `allocation[d]` is the logical allocation and `reserved[d]` is physical capacity not yet confirmed free. `available = max(0, limit - sum(allocation) - sum(reserved))`.

Every request is for a positive number of steps and a charger has at most one outstanding request. T9 grants only when the FIFO is empty and the full request fits. Otherwise T10 appends it at the tail. T11 validates releases against the current ledger and serves only FIFO heads that fit; no later request may bypass a head that does not fit. On T13 the coordinator reduces its logical ledger before processing another grant. It reserves each revoked amount until the corresponding `ReductionConfirmed`; that confirmation is T12. After each relevant input, the coordinator locally evaluates `ShedProgress` (T15); this is a decision completion check, not an inter-component message, so it is not separately logged. T13 batches the final target for each affected charger into one command. If another limit reduction arrives during shedding, T13 revises the desired target but does not send a second command to a charger that already has an outstanding reduction; after its confirmation, the coordinator sends a follow-up command if needed. The coordinator leaves `Shedding` once the limit is met and all physical changes are confirmed. T16 handles a charger fault without treating an unconfirmed physical change as complete. Messages with stale, duplicate, malformed, or mismatched amounts are logged and ignored; initial grid limits are start-time configuration, while later limit changes use T13/T14.


### 3.2 Main scenario with internal interactions (S1)

For this first EV version, S1 is a normal charging session on charger A: a
vehicle connects, A requests one power step, the coordinator grants it because
the grid budget permits it, the hardware confirms that the setpoint is
applied, and the vehicle disconnects after charging. Charger B remains idle.
This makes explicit the working assumption needed until the EV scenario is
defined in `TEST.md`. The message vocabulary and log spellings are defined in
Table 4. On disconnect, the controller releases the allocation only after the
hardware confirms `SetPower(0)`, as specified by M1 and the scenario tests.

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

**Figure 5.** *Main EV charging scenario S1, showing the user, both charger
controllers and their hardware, the power coordinator, and the grid hardware.
The scenario assumes sufficient grid capacity and a successful hardware
confirmation. Charger B remains idle; charger A releases its allocation only
after zero power is confirmed.*

### 3.3 State machines

The state machines define each controller's decisions. A decision function
maps its current state and one input to a next state and actions; it performs
no I/O, threading or clock reads. The component thread executes those actions.

**M1: ChargerController**

`Charging` includes the interval in which a granted setpoint is awaiting
hardware confirmation. `Reducing` includes an outstanding lower setpoint or
zero-power command. The controller starts `FAULT_TIMEOUT` with each setpoint
command, stops it on a matching confirmation, and releases a power step only
after zero power is confirmed on unplug. If a connected charger confirms a
coordinator-ordered reduction to zero, it reports the reduction and requests
power again, returning to FIFO waiting.

```mermaid
stateDiagram-v2
    direction LR
    [*] --> Idle
    Idle --> WaitingPower: T1 Connected / RequestPower(step)
    WaitingPower --> Charging: T2 Grant(step) / SetPower(step), StartTimer(FAULT_TIMEOUT)
    Charging --> Charging: T3 PowerApplied(step) / StopTimer
    Charging --> Reducing: T4 ReducePower(target) [0 <= target < current] / SetPower(target), StartTimer(FAULT_TIMEOUT)
    Reducing --> Charging: T5 PowerApplied(target) [target > 0] / StopTimer, ReductionConfirmed(current,target)
    Reducing --> WaitingPower: T5 PowerApplied(0) [still connected] / StopTimer, ReductionConfirmed(current,0), RequestPower(step)
    Charging --> Reducing: T6 Disconnected / SetPower(0), StartTimer(FAULT_TIMEOUT)
    Reducing --> Idle: T7 PowerApplied(0) [unplugged] / StopTimer, Release(current)
    WaitingPower --> Fault: T8 HardwareFailure / Alarm, ChargerFaulted
    Charging --> Fault: T8 Timeout or HardwareFailure / Alarm, ChargerFaulted
    Reducing --> Fault: T8 Timeout or HardwareFailure / Alarm, ChargerFaulted
    Fault --> Fault: all inputs ignored (latched)
```

**Figure 6.** *M1, the EV charger controller. T1–T8 identify its transitions.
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

The coordinator machine M2 is specified in section 3.1 alongside the message
contract it governs. Its transitions T9–T16 and ignored inputs are part of
the design conformance review.

### 3.4 Implementation modules and dependencies


Each implementation module is a Java class in package `evcharging`, and each
component exposes the function `onInput` described by its state machine.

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
| `ChargingSystem` | system lifecycle: creates the bounded queues for all active components, starts and stops their threads, and exposes only the fake hardware interfaces needed by the scenario driver; it knows nothing about scenario scripts | `start(initialLimit, requestSteps, hardwareConfig, timing, context)`; hardware input interfaces; `stop()` |
| `ChargerController` | one bay's M1 state machine, local setpoint and confirmation deadline; its state belongs to its own thread | `State`; pure `onInput(state, message)` (D4); `run`, the controller thread; `ALLOCATION_LIMIT`, `SHED_LIMIT`, `FAULT_TIMEOUT` as start-time values (D9) |
| `PowerCoordinator` | M2; sole owner of the current grid limit, allocation ledger, physical reservations and FIFO queue | `State`; pure `onInput(state, message)`; `run`, the coordinator thread; deterministic round-robin shedding policy |
| `ChargerHardware` | one fake driver per bay: connection sensor, setpoint actuator, confirmation, and configured fault injection | `Config`; bounded-inbox `run` thread; scenario-facing `PlugIn` and `Unplug` inputs |
| `GridHardware` | fake grid-limit sensor; forwards changed limits once and in order | bounded-inbox `run` thread; scenario-facing grid-limit input |
| `RunContext` | the only shared run data: monotonic clock, synchronized event log, and atomic stop flag. The log reads the clock while appending so recorded order and timestamps agree; stop is set by `ChargingSystem.stop` and observed by every thread | `now`, `log`, `stop`, `stopped`; bounded queue helpers and thread join/lifecycle helpers |
| `Messages` | immutable message vocabulary and event-log entries from section 3.1 | EV domain records/sealed message types and `Entry`; `toString` renders the exact tracecheck form |

Apart from messages in bounded queues and `RunContext`, nothing is shared
between component threads (D1). Each component's `run` is its thread, started
by `ChargingSystem.start` and ended by `ChargingSystem.stop`. Every message
between components is logged with its time in `RunContext` (D8); all timing
parameters and fake-hardware settings are supplied when the system starts
(D9).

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
| D12 | The coordinator revises its ledger one power step at a time in deterministic round-robin order A then B until the new limit is met, then sends one reduction command per affected charger to the resulting target. If a target changes while a command is outstanding, the follow-up waits for its confirmation. | Makes shedding outcomes reproducible while keeping each charger to one outstanding hardware command, so the complete reduction can meet `SHED_LIMIT`. | P1, P3 |

### 3.6 Fake hardware

`ChargerHardware` (one per bay) and `GridHardware` stand in for real drivers
(D3, C3). Each runs on its own thread with a bounded inbox, decides nothing for
the controllers, and writes nothing to the event log: their messages are logged
by the component that receives them (D8). The scenario driver sends them the
external actions. The scenario file syntax is in [TEST.md](TEST.md), section 3.3.

#### Table 7. `ChargerHardware`

| Input | From | What the hardware does |
|---|---|---|
| `PlugIn` | scenario driver | If the bay is empty: marks it occupied and sends `Connected` at once. Otherwise ignores it. |
| `Unplug` | scenario driver | If the bay is occupied: marks it empty and sends `Disconnected` at once. Otherwise ignores it. |
| `SetPower(n)` | controller | Sends `PowerApplied(n)` after `ACTUATION_TIME`, whether or not a vehicle is connected. A new `SetPower` received before that replaces the pending one, which is never confirmed. |
| `Alarm` | controller | Records the alarm. Sends nothing back. |

The hardware keeps reading its inbox while an actuation is pending: it waits on
a deadline and does not sleep through it.

**Fault injection.** At most one fault per bay, set at start. It applies to the
k-th `SetPower` that the bay's hardware receives, counted from 1 over the whole
run. Other commands behave normally.

| Fault | Behaviour for the k-th `SetPower` |
|---|---|
| `silent` | No reply. The controller's `FAULT_TIMEOUT` expires (E1, P4). |
| `fail` | Sends `HardwareFailure` after `ACTUATION_TIME`, instead of `PowerApplied` (E1, P4). |

#### Table 8. `GridHardware`

| Input | From | What the hardware does |
|---|---|---|
| new limit `L` | scenario driver | If `L` differs from the last limit: sends `GridLimitChanged(L)` to the coordinator, once and in order (AS3). Otherwise sends nothing. |

The initial limit is a start-time setting given to both `PowerCoordinator` and
`GridHardware`. It is not sent as a message and does not appear in the log.

#### Start-time settings

| Setting | Given to | Default |
|---|---|---|
| initial grid limit, in power steps | `PowerCoordinator`, `GridHardware` | none (required) |
| steps requested by each charger | `ChargerController` A and B | 1 |
| `ACTUATION_TIME` | `ChargerHardware` A and B | value in TEST.md, section 3.4 |
| fault (command number and kind) | `ChargerHardware` A or B | none |

All power values in messages and logs are whole numbers of power steps.
