# Project rules for AI agents

These rules apply to the EV charging controller in this repository. Read
`SPEC.md` first and `TEST.md` second; they are the behavioral reference. If
the implementation and specification disagree, stop and report the mismatch.
Do not change a requirement just to make a test pass.

## Architecture

- The system has two charger controllers, A and B, and one power coordinator.
  Each active component owns its state, one thread and one bounded inbox.
- Each component has a pure decision function (`onInput`): it maps state and
  one input message to a next state and actions. It performs no I/O, queue
  operations, thread management, sleeping, or clock reads. Its thread carries
  out the actions returned by the decision function.
- `ChargingSystem.start` creates all bounded queues, wires the components,
  creates the `RunContext`, and starts controller, coordinator and fake-hardware
  threads. Components never obtain queues from one another; the system startup
  is the only place that wires them. The system knows nothing about scenarios.
- The environment is the vehicle users and grid-limit changes. A scenario
  driver plays them and interacts only with `ChargerHardware` or
  `GridHardware`; fake hardware runs inside the system and does not decide for
  the controllers.
- The controller uses the real monotonic clock. Tests may run faster by
  scaling named durations and fake actuation/environment timing together; the
  controller itself never uses a faster clock.
- Only bounded message queues and `RunContext` are shared between components.
  `RunContext` contains only the monotonic clock, synchronized event log, and
  atomic stop flag. Follow SPEC.md section 3.4 for how each is protected.
- Log every component message in the exact format defined in SPEC.md section
  3.1. Scenario inputs and expected logs live in `scenarios/`; expected logs
  are written from SPEC.md and TEST.md, never copied from program output.

## Conventions

- Every duration is a named constant matching SPEC.md or TEST.md.
- Work one small task at a time and preserve test-first scenario development:
  derive the expected log from the specification, observe the relevant test
  fail for the intended missing behavior, implement, then check all scenarios.
- Never edit an expected log just to make implementation output pass. If a
  test exposes disagreement between the implementation, specification, or
  expected log, stop and identify which artifact needs correction.
- Thread tests use at least 500 ms between independent scripted events unless
  the expected log explicitly allows all possible orders.
- Preserve traceability: requirements and scenarios use their IDs. Code that
  provides a property includes `// Implements: P1`; a test checking one uses
  `// Verifies: P1`. State which IDs a change serves.

## Forbidden

- Shared mutable component state outside component ownership and
  `RunContext`; send messages instead.
- Unbounded queues or any non-approved dependency.
- Sleeping, reading the clock, or performing I/O inside `onInput`.
- Editing scenario expected logs based on actual program output.
