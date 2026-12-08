# Project rules for the Java implementation

Read `../AGENTS.md`, then `../SPEC.md` and `../TEST.md`. They define the
architecture, behavior, message protocol, and scenarios. This implementation
uses Java 21 or later, Maven, and the `evcharging` package.

## Architecture

- `ChargerController` A and B and `PowerCoordinator` are active objects: each
  owns its state and a dedicated platform thread. Each has one bounded inbox.
- `onInput` is a pure decision function. It receives the current state and a
  message and returns the next state and actions. It must not read the clock,
  sleep, perform I/O, touch a queue, start a thread, or mutate shared state.
- Component threads execute the returned actions. They communicate only by
  immutable messages sent through their inboxes.
- `ChargingSystem.start` creates every `ArrayBlockingQueue`, wires all
  components and fake hardware, creates the `RunContext`, and starts the
  threads. `ChargingSystem.stop` signals shutdown and joins them. No component
  may create or obtain another component's queue.
- `ChargerHardware` and `GridHardware` are fake drivers running on dedicated
  threads. The scenario driver interacts with their public input interfaces,
  not with controller or coordinator state.
- `RunContext` holds only the monotonic clock, synchronized event log, and
  atomic stop flag. Do not put component state or configuration there.
- `Messages` defines the immutable EV message and log-entry types. Render each
  log entry exactly as specified in `../SPEC.md`, section 3.1.
- Scenario tests read `../scenarios/`, run the real component threads, check
  P1 over the complete log, and compare expected logs with
  `../tracecheck/tracecheck.py`. Do not reimplement tracecheck.

## Java rules

- Use `ArrayBlockingQueue` for every component inbox; queue capacity and timed
  offer/poll behavior must be explicit. Do not use an unbounded queue.
- Use Java 21+ and the standard library, plus JUnit 5 for tests. Do not add a
  dependency without approval.
- Keep `onInput` exhaustive. When using pattern matching `switch` over the
  sealed message hierarchy, handle every permitted message type and do not add
  a `default` branch that hides a missing case.
- Do not use `synchronized`, explicit locks, or `volatile` in components;
  state belongs to the component thread. Synchronization is confined to the
  event log and other mechanisms explicitly specified for `RunContext`.
- Compile with `-Xlint:all -Werror`; alternatively, configure SpotBugs or
  Error Prone and fail the build on findings. No compiler warnings are
  accepted.
- Do not swallow exceptions. When shutdown interrupts a thread, restore the
  interrupt flag and exit cleanly. Do not use `null` as a message or
  `Thread.sleep` for timing.

## Test and traceability conventions

- Run `mvn test` from this directory when implementation changes are made; the
  test that discovers scenarios must fail if `../scenarios/` has no scenarios.
- Add scenario input and expected log together. Derive expected logs only
  from the specification and test plan, never from actual logs.
- Name timing values as constants from SPEC.md or TEST.md. Scale the test
  driver and fake environment together; production component threads use the
  real monotonic clock.
- Preserve IDs in comments: production code uses `// Implements: P1` and
  tests use `// Verifies: P1` for the property they cover.
