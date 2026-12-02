# Electric Vehicle Charging Controller (TACS_G12)

Prepared for the master's course Advanced Software Construction Techniques
(TACS), MEIC - Faculty of Engineering of the University of Porto (FEUP),
2026/27, for Assignment II: Agentic MDE for Embedded Controllers - behavioural
models (state machines, sequence diagrams, and temporal properties) turned into
concurrent code by AI agents, and checked by timed scenario tests.

**Group:** TACS_G12  
**Problem:** #2 - Electric vehicle charging with a shared power limit

## Overview

This system is a dual-charger Electric Vehicle (EV) charging controller built as
active objects, each running on its own dedicated OS thread and communicating
exclusively over bounded blocking queues:

- **Two Charger Controllers (`ChargerController` A and B):** each manages one
  charging bay, handles vehicle plug-in/unplug events, requests power steps, and
  enforces power reduction when instructed.
- **Power Coordinator (`PowerCoordinator`):** owns the shared resource - the
  available power budget, allocated in fixed steps - and manages waiting
  chargers and power-shedding when the grid limit drops.
- **Fake Hardware (`ChargerHardware` and `GridHardware`):** dedicated threads
  that simulate vehicles plugging in/out, power delivery, and dynamic grid
  power-limit changes, driven by timed scenario scripts.

## Repository Structure

| Deliverable | Path | Description |
|---|---|---|
| Specification | [SPEC.md](SPEC.md) | Context, functional requirements (journeys & flows), temporal properties (`P1`–`P4`), communication/sequence/state-machine diagrams, and design decisions |
| Test Plan | [TEST.md](TEST.md) | Verification criteria, scenario specifications (`S1`–`S5`), coverage matrix, and test architecture |
| Scenarios | [scenarios/](scenarios/) | Scenario input files (`.txt`) and expected event logs (`.expected.txt`) |
| Log Checker | [tracecheck/](tracecheck/README.md) | Provided Python utility (`tracecheck.py`) that compares actual logs against expected logs in order and within time bounds (adapted from the `airlock` worked example) |
| Agent Context | [AGENTS.md](AGENTS.md) | Architectural constraints, coding rules, and test-first workflow for AI coding agents |
| Agent Skills | [.github/skills/](.github/skills/) | Reusable agent workflows (`add-scenario`, `derive-expected-log`, `review-state-machine`) adapted from the `airlock` worked example |
| Agent Log | [AGENT_LOG.md](AGENT_LOG.md) | Record of prompts, agent outputs, accepted changes, and rejected/corrected mistakes |
| Retrospective | [RETROSPECTIVE.md](RETROSPECTIVE.md) | Team reflection on human-agent collaboration, mistakes caught, and individual reflections |
| Java Implementation | [java/](java/) | Maven project (Java 21+, JUnit 5) containing the controller, fake hardware, and scenario test runner |

## Run It

The test suite runs every scenario on real threads (10× faster than real time)
and verifies each resulting event log with `tracecheck` (requires **Java 21+**,
**Maven**, and **Python 3.8+**):

```bash
cd java
mvn test