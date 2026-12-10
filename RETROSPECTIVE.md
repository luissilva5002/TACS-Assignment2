## Person 1

I couldn't give two quacks about this project, but I've learned that agents work well by scaling in an ordered manner: we had an initial checklist based on the template project, which eased the generation of `SPEC.md` and `TEST.md`, which then allowed a well-defined generation of code for the assignment.

The only major mistake I spotted from the agent was during the early stage of `SPEC.md`, where it directly wrote in multiple places that there was missing information in `README.md`, rather than consulting the situation first.

We do not specify a proper abstraction for real hardware (providing instead a standalone simulator) since it may depend heavily on the hardware specification from which middleware could be created. As an improvement, I believe that `SPEC.md` could be smaller by reducing repetitions and other potentially redundant specifications, since its size likely slowed down the agent.

## Person 2 - test and oracle analysis, individual reflection

I wrote the expected logs for S1–S3 before the `ChargerController` implementation was committed. The commit history shows the scenario files and oracles in `52f6955`, followed by the controller in `41d5d87`. The logs came from the specification: S1 checks a normal grant, confirmation, disconnect and release; S2 checks two chargers sharing the limit and a later limit increase; S3 checks reductions and the missing zero-power confirmation, timeout and fault. These traces make message ordering, setpoints, releases and alarms visible. The test harness was not present with the scenario commit, so I cannot claim there was a recorded failing test run before implementation.

The controller tests exercise its decision function against M1. They check ignored duplicate and out-of-order inputs while waiting, reducing and faulted; stale versus matching power confirmations; stopping a matching timer and starting a replacement timer for a new reduction; release only after zero is confirmed; and timeout or hardware failure latching a fault without releasing the allocation. S1–S3 also check the threaded behavior through their event logs. The S4/S5 work added scenario coverage for waiting and concurrent requests; the project test plan runs alternatives repeatedly.

The pure decision function made it easier to check each input against M1 without involving thread timing. The scenario oracles also let me review behavior at the component boundary. One weakness was that the scenario commits came before there was a runnable Java test harness, so the history does not show the intended test-first failing run. I would build the harness earlier and capture that failing run before implementing the controller.

## Person 3 - Environment, Testing and Individual Reflection

I worked on the simulated hardware, the scenario runner, and the final testing. This involved ensuring that we could simulate the chargers, inject errors, and run scenarios automatically against their expected logs.

For the final stage, I ran the tests and attempted to introduce bugs to see if they were caught. Two mutations were detected, but `no_reserve` was not. This indicated that we lacked a test for capacity reserved during an unconfirmed power reduction. With the agent's help, I added that test, bringing the total to 20 passing tests.

I also ran the scenarios with `REPEAT=10` to check for concurrency issues. Everything passed. Working with the agent made things faster, but I learned that I shouldn't rely solely on passing tests. Mutation testing helped me uncover something we had missed. Next time, I would introduce it earlier instead of leaving most of the validation until the end.