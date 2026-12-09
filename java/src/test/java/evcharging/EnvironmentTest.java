package evcharging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import evcharging.Messages.ChargerInput;
import evcharging.Messages.Connected;
import evcharging.Messages.ControllerInput;
import evcharging.Messages.CoordinatorInput;
import evcharging.Messages.GridLimit;
import evcharging.Messages.GridLimitChanged;
import evcharging.Messages.HardwareFailure;
import evcharging.Messages.PlugIn;
import evcharging.Messages.PowerApplied;
import evcharging.Messages.SetPower;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import org.junit.jupiter.api.Test;

/** The test environment on its own: fake hardware, scenario parser and P1 check. */
class EnvironmentTest {
    private static final Duration WAIT = Duration.ofMillis(200);

    @Test
    void chargerHardwareConfirmsAndInjectsFaults() throws InterruptedException {
        for (var kind : ChargerHardware.FaultKind.values()) {
            RunContext context = new RunContext();
            BlockingQueue<ChargerInput> inbox = RunContext.queue();
            BlockingQueue<ControllerInput> out = RunContext.queue();
            var config = new ChargerHardware.Config(Duration.ofMillis(10),
                    Optional.of(new ChargerHardware.Fault(2, kind)));
            Thread thread = Thread.ofPlatform()
                    .start(new ChargerHardware(config, inbox, out, context));
            try {
                context.send(inbox, new PlugIn());
                context.send(inbox, new PlugIn());
                assertEquals(Optional.of(new Connected()), context.receive(out, WAIT));
                context.send(inbox, new SetPower(2));
                assertEquals(Optional.of(new PowerApplied(2)), context.receive(out, WAIT));
                context.send(inbox, new SetPower(0));
                Optional<ControllerInput> reply = kind == ChargerHardware.FaultKind.FAIL
                        ? Optional.of(new HardwareFailure()) : Optional.empty();
                assertEquals(reply, context.receive(out, WAIT));
            } finally {
                context.stop();
                thread.join();
            }
        }
    }

    @Test
    void gridHardwareReportsOnlyChanges() throws InterruptedException {
        RunContext context = new RunContext();
        BlockingQueue<GridLimit> inbox = RunContext.queue();
        BlockingQueue<CoordinatorInput> out = RunContext.queue();
        Thread thread = Thread.ofPlatform().start(new GridHardware(2, inbox, out, context));
        try {
            context.send(inbox, new GridLimit(2));
            context.send(inbox, new GridLimit(1));
            assertEquals(Optional.of(new GridLimitChanged(1)), context.receive(out, WAIT));
        } finally {
            context.stop();
            thread.join();
        }
    }

    @Test
    void parserRejectsBadFiles() {
        for (List<String> bad : List.of(
                List.of("plug A at 0"),
                List.of("initial_limit = 2", "plug C at 0"),
                List.of("initial_limit = 2", "plug A at 5"),
                List.of("initial_limit = 2", "initial_limit = 3"),
                List.of("initial_limit = 2", "plug A at 100", "unplug A at 0"))) {
            assertThrows(IllegalArgumentException.class, () -> ScenarioRunner.parse("bad", bad));
        }
    }

    // Verifies: P1
    @Test
    void p1CheckSeesAnOverGrant() {
        List<String> log = List.of("CoordOut(Grant(A, 2))", "CoordOut(Grant(B, 1))");
        assertTrue(EvChargingTest.p1Violation(2, log).isPresent());
        assertTrue(EvChargingTest.p1Violation(3, log).isEmpty());
    }

    @Test
    // Verifies: P1 is replayed after each ledger event, including releases.
    void p1RejectsReleaseLargerThanTheRemainingAllocation() {
        List<String> log = List.of(
                "CoordOut(Grant(A, 2))",
                "CoordIn(GridLimitChanged(1))",
                "CoordOut(ReducePower(A, 1))",
                "Out(A, Release(2))");
        assertTrue(EvChargingTest.p1Violation(2, log).isPresent());
    }
}
