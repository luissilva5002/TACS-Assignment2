package evcharging;

import static evcharging.Messages.Connected;
import static evcharging.Messages.ChargerFaulted;
import static evcharging.Messages.Disconnected;
import static evcharging.Messages.Grant;
import static evcharging.Messages.HardwareFailure;
import static evcharging.Messages.PowerApplied;
import static evcharging.Messages.ReducePower;
import static evcharging.Messages.ReductionConfirmed;
import static evcharging.Messages.Release;
import static evcharging.Messages.SendCoordinator;
import static evcharging.Messages.SendHardware;
import static evcharging.Messages.Alarm;
import static evcharging.Messages.SetPower;
import static evcharging.Messages.StartTimerAction;
import static evcharging.Messages.StopTimerAction;
import static evcharging.Messages.Timeout;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Regression checks for M1 messages that arrive out of order and timer transitions. */
class ChargerControllerTest {
    private static final int REQUESTED_STEPS = 1;

    @Test
    // Verifies: M1, ignored WaitingPower and stale Grant inputs.
    void waitingPowerIgnoresDuplicateAndOutOfOrderInputs() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.WAITING_POWER, 0, 0, false);
        List<Messages.ControllerInput> ignored = List.of(
                new Connected(), new Disconnected(), new Grant(2), new PowerApplied(1),
                new ReducePower(1), new Timeout());

        for (Messages.ControllerInput input : ignored) {
            assertEquals(new ChargerController.Decision(state, List.of()),
                    ChargerController.onInput(state, input, REQUESTED_STEPS), input.toString());
        }
    }

    @Test
    // Verifies: M1, ignored inputs while one reduction is outstanding.
    void reducingIgnoresPlugChangesCommandsAndStaleConfirmations() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.REDUCING, 2, 1, false);
        List<Messages.ControllerInput> ignored = List.of(
                new Connected(), new Disconnected(), new Grant(1),
                new ReducePower(0), new ReducePower(1), new PowerApplied(2));

        for (Messages.ControllerInput input : ignored) {
            assertEquals(new ChargerController.Decision(state, List.of()),
                    ChargerController.onInput(state, input, REQUESTED_STEPS), input.toString());
        }
    }

    @Test
    // Verifies: M1 T3, matching confirmations cancel their timer; stale ones do not.
    void matchingConfirmationStopsTimerAndStaleConfirmationDoesNot() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.CHARGING, 1, 1, false);

        assertEquals(new ChargerController.Decision(state, List.of()),
                ChargerController.onInput(state, new PowerApplied(0), REQUESTED_STEPS));
        assertEquals(new ChargerController.Decision(state, List.of(new StopTimerAction())),
                ChargerController.onInput(state, new PowerApplied(1), REQUESTED_STEPS));
    }

    @Test
    // Verifies: M1 T4, a new setpoint starts a replacement confirmation deadline.
    void reductionCommandReplacesSetpointAndStartsANewConfirmationTimer() {
        ChargerController.State charging = new ChargerController.State(
                ChargerController.Phase.CHARGING, 2, 2, false);
        ChargerController.State reducing = new ChargerController.State(
                ChargerController.Phase.REDUCING, 2, 1, false);

        assertEquals(new ChargerController.Decision(reducing,
                        List.of(new SendHardware(new SetPower(1)), new StartTimerAction())),
                ChargerController.onInput(charging, new ReducePower(1), 2));
    }

    @Test
    // Verifies: M1 T4 allows the coordinator to shed the last allocated step to zero.
    void reductionToZeroStartsHardwareConfirmation() {
        ChargerController.State charging = new ChargerController.State(
                ChargerController.Phase.CHARGING, 1, 1, false);
        ChargerController.State reducing = new ChargerController.State(
                ChargerController.Phase.REDUCING, 1, 0, false);

        assertEquals(new ChargerController.Decision(reducing,
                        List.of(new SendHardware(new SetPower(0)), new StartTimerAction())),
                ChargerController.onInput(charging, new ReducePower(0), 1));
    }

    @Test
    // Verifies: M1 T5, the matching reduction is reported only after confirmation.
    void reducingConfirmationStopsTimerAndReportsTheAppliedChange() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.REDUCING, 2, 1, false);
        ChargerController.State next = new ChargerController.State(
                ChargerController.Phase.CHARGING, 1, 1, false);

        assertEquals(new ChargerController.Decision(next, List.of(new StopTimerAction(),
                        new SendCoordinator(new ReductionConfirmed(2, 1)))),
                ChargerController.onInput(state, new PowerApplied(1), REQUESTED_STEPS));
    }

    @Test
    // Verifies: M1 T4/T5, zero-setpoint shedding returns the connected charger to FIFO waiting.
    void confirmedZeroReductionRequeuesConnectedCharger() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.REDUCING, 2, 0, false);
        ChargerController.State waiting = new ChargerController.State(
                ChargerController.Phase.WAITING_POWER, 0, 0, false);

        assertEquals(new ChargerController.Decision(waiting, List.of(
                        new StopTimerAction(),
                        new SendCoordinator(new ReductionConfirmed(2, 0)),
                        new SendCoordinator(new Messages.RequestPower(REQUESTED_STEPS)))),
                ChargerController.onInput(state, new PowerApplied(0), REQUESTED_STEPS));
    }

    @Test
    // Verifies: M1 T7, allocation is released only after confirmed zero power.
    void zeroConfirmationStopsTimerAndReleasesOnlyAfterUnplug() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.REDUCING, 1, 0, true);

        assertEquals(new ChargerController.Decision(ChargerController.State.initial(),
                        List.of(new StopTimerAction(), new SendCoordinator(new Release(1)))),
                ChargerController.onInput(state, new PowerApplied(0), REQUESTED_STEPS));
    }

    @Test
    // Verifies: M1, Fault is latched and later messages cannot restart charging.
    void faultIsLatchedAndIgnoresLaterInputs() {
        ChargerController.State state = new ChargerController.State(
                ChargerController.Phase.FAULT, 1, 0, true);
        List<Messages.ControllerInput> ignored = List.of(
                new Connected(), new Disconnected(), new Grant(1), new ReducePower(1),
                new PowerApplied(0), new Timeout());

        for (Messages.ControllerInput input : ignored) {
            assertEquals(new ChargerController.Decision(state, List.of()),
                    ChargerController.onInput(state, input, REQUESTED_STEPS), input.toString());
        }
    }

    @Test
    // Verifies: M1 T8, timeout and explicit failure alarm without releasing allocation.
    void timeoutOrHardwareFailureLatchesFaultAndDoesNotReleaseAllocation() {
        ChargerController.State charging = new ChargerController.State(
                ChargerController.Phase.CHARGING, 1, 1, false);
        ChargerController.State fault = new ChargerController.State(
                ChargerController.Phase.FAULT, 1, 1, false);
        List<Messages.Action> expected = List.of(
                new SendHardware(new Alarm()), new SendCoordinator(new ChargerFaulted()));

        assertEquals(new ChargerController.Decision(fault, expected),
                ChargerController.onInput(charging, new Timeout(), REQUESTED_STEPS));
        assertEquals(new ChargerController.Decision(fault, expected),
                ChargerController.onInput(charging, new HardwareFailure(), REQUESTED_STEPS));
    }

    @Test
    // Verifies: M1 T2, grant sets power and starts the confirmation timer.
    void grantStartsConfirmationTimerAndCommandsGrantedSetpoint() {
        ChargerController.State waiting = new ChargerController.State(
                ChargerController.Phase.WAITING_POWER, 0, 0, false);
        ChargerController.State charging = new ChargerController.State(
                ChargerController.Phase.CHARGING, 1, 1, false);

        assertEquals(new ChargerController.Decision(charging,
                        List.of(new SendHardware(new SetPower(1)), new StartTimerAction())),
                ChargerController.onInput(waiting, new Grant(1), REQUESTED_STEPS));
    }
}
