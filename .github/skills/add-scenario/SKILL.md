---
name: add-scenario
description: Adds one EV charging scenario and an independent expected log from TEST.md and SPEC.md, then runs the Java scenario test to confirm the new behavior is missing. Does not implement controller behavior.
---

# Add an EV charging scenario and observe the test-first failure

This is the scenario-authoring step of the test-first workflow in `TEST.md`
and `AGENTS.md`. Stop after confirming that the new scenario fails for the
intended missing behavior.

## Steps

1. Read `TEST.md`, section 2. Use the first scenario S1–S5 that lacks its
   input and expected-log files, unless the user names a scenario.
2. Read its setup and actions. Write `scenarios/<name>.txt` in the exact
   section 3.3 format, beginning with a comment naming S1–S5 and the journeys,
   flows, properties, and transition IDs it checks.
3. Read the relevant parts of `SPEC.md`, `TEST.md`, and
   `tracecheck/README.md`. Derive `scenarios/<name>.expected.txt` independently
   from those documents and the scenario input. Never inspect implementation
   code or actual logs while deriving it.
4. Include the exact EV message spellings from SPEC.md Table 4. Add transition
   IDs in comments, explicit alternatives for permitted races, and time bounds
   for ALLOCATION_LIMIT, SHED_LIMIT, and FAULT_TIMEOUT where required.
5. Run `mvn test` from `java/` and inspect the first tracecheck difference.
   The test should fail because the specified behavior is not implemented.
   If parsing or scenario execution fails, fix the scenario or test driver,
   not the expected behavior. If it passes, report that fact without weakening
   the scenario.
6. Stop and report the two scenario files, the test command/result, the first
   difference, and the IDs covered. Do not implement the controller.

## Never

- Change `ChargerController`, `PowerCoordinator`, their state machines, or
  unrelated scenarios as part of this task.
- Copy `target/scenarios/*.actual.txt` into an expected log.
- Change an expected log to match the program.
- Omit a race alternative or a required named time bound to make a test pass.
