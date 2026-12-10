## Person 1

I couldn't give two quacks about this project, but I've learned that agents work well by scaling in an ordered manner: we had an initial checklist based on the template project, which eased the generation of `SPEC.md` and `TEST.md`, which then allowed a well-defined generation of code for the assignment.

The only major mistake I spotted from the agent was during the early stage of `SPEC.md`, where it directly wrote in multiple places that there was missing information in `README.md`, rather than consulting the situation first.

We do not specify a proper abstraction for real hardware (providing instead a standalone simulator) since it may depend heavily on the hardware specification from which middleware could be created. As an improvement, I believe that `SPEC.md` could be smaller by reducing repetitions and other potentially redundant specifications, since its size likely slowed down the agent.

## Person 2 - test and oracle analysis, individual reflection

I defined the expected logs for scenarios S1–S3 before implementing ChargerController, though without a Java test harness yet, there is no recorded failing test baseline. Based on the specification, these scenarios validate normal grants and releases (S1), shared power limits (S2), and reductions, timeouts, and faults (S3) by tracking message order, setpoints, and alarms.   

The unit tests evaluate the pure decision function against M1, checking out-of-order inputs, stale confirmations, timer replacements, zero-power releases, and fault latching, without thread-timing interference. Meanwhile, event logs for S1-S3 and S4-S5 verify threaded execution across waiting and concurrent requests.

Designing the decision logic as a pure function simplified testing against M1, while the oracles clarified component-boundary behavior. Next time, I would build the test harness first to capture that initial failing run before writing controller code.
## Person 3 - Environment, Testing and Individual Reflection

I worked on the simulated hardware, the scenario runner, and the final testing. This involved ensuring that we could simulate the chargers, inject errors, and run scenarios automatically against their expected logs.

For the final stage, I ran the tests and attempted to introduce bugs to see if they were caught. Two mutations were detected, but `no_reserve` was not. This indicated that we lacked a test for capacity reserved during an unconfirmed power reduction. With the agent's help, I added that test, bringing the total to 20 passing tests.

I also ran the scenarios with `REPEAT=10` to check for concurrency issues. Everything passed. Working with the agent made things faster, but I learned that I shouldn't rely solely on passing tests. Mutation testing helped me uncover something we had missed. Next time, I would introduce it earlier instead of leaving most of the validation until the end.