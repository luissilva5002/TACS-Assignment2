package evcharging;

import static evcharging.Messages.Action;
import static evcharging.Messages.Bay;
import static evcharging.Messages.ChargerFaulted;
import static evcharging.Messages.Connected;
import static evcharging.Messages.ControllerInput;
import static evcharging.Messages.CoordinatorInput;
import static evcharging.Messages.Disconnected;
import static evcharging.Messages.FromCharger;
import static evcharging.Messages.Grant;
import static evcharging.Messages.HardwareCommand;
import static evcharging.Messages.HardwareFailure;
import static evcharging.Messages.PowerApplied;
import static evcharging.Messages.ReducePower;
import static evcharging.Messages.ReductionConfirmed;
import static evcharging.Messages.Release;
import static evcharging.Messages.RequestPower;
import static evcharging.Messages.SendCoordinator;
import static evcharging.Messages.SendHardware;
import static evcharging.Messages.SetPower;
import static evcharging.Messages.StartTimerAction;
import static evcharging.Messages.StopTimerAction;
import static evcharging.Messages.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** One active charger controller, owning its state and thread. */
public final class ChargerController implements Runnable {
    public enum Phase { IDLE, WAITING_POWER, CHARGING, REDUCING, FAULT }

    public record State(Phase phase, int allocation, int target, boolean unplugged) {
        public State {
            Objects.requireNonNull(phase);
        }

        public static State initial() {
            return new State(Phase.IDLE, 0, 0, false);
        }
    }

    public record Decision(State state, List<Action> actions) {
        public Decision {
            Objects.requireNonNull(state);
            actions = List.copyOf(actions);
        }
    }

    private final Bay bay;
    private final int requestedSteps;
    private final long faultTimeoutNanos;
    private final RunContext context;
    private final BlockingQueue<ControllerInput> inbox;
    private final BlockingQueue<CoordinatorInput> coordinatorInbox;
    private final BlockingQueue<? super HardwareCommand> hardwareInbox;
    private State state = State.initial();
    private long deadlineNanos;
    private boolean timerActive;

    public ChargerController(Bay bay, int requestedSteps, Duration faultTimeout,
            RunContext context, BlockingQueue<ControllerInput> inbox,
            BlockingQueue<CoordinatorInput> coordinatorInbox,
            BlockingQueue<? super HardwareCommand> hardwareInbox) {
        this.bay = Objects.requireNonNull(bay);
        if (requestedSteps < 1) {
            throw new IllegalArgumentException("requestedSteps must be positive");
        }
        this.requestedSteps = requestedSteps;
        Objects.requireNonNull(faultTimeout);
        if (faultTimeout.isZero() || faultTimeout.isNegative()) {
            throw new IllegalArgumentException("faultTimeout must be positive");
        }
        this.faultTimeoutNanos = faultTimeout.toNanos();
        this.context = Objects.requireNonNull(context);
        this.inbox = Objects.requireNonNull(inbox);
        this.coordinatorInbox = Objects.requireNonNull(coordinatorInbox);
        this.hardwareInbox = Objects.requireNonNull(hardwareInbox);
    }

    /** Implements: P1, P2, P3, P4; M1 T1–T8. Pure state-to-state decision. */
    public static Decision onInput(State current, ControllerInput input, int requestedSteps) {
        Objects.requireNonNull(current);
        Objects.requireNonNull(input);
        if (requestedSteps < 1) {
            throw new IllegalArgumentException("requestedSteps must be positive");
        }
        List<Action> actions = new ArrayList<>();
        State next = current;

        if (current.phase() == Phase.FAULT) {
            return new Decision(current, actions);
        }

        switch (input) {
            case Connected ignored -> {
                if (current.phase() == Phase.IDLE) {
                    actions.add(new SendCoordinator(new RequestPower(requestedSteps)));
                    next = new State(Phase.WAITING_POWER, 0, 0, false);
                }
            }
            case Disconnected ignored -> {
                if (current.phase() == Phase.CHARGING) {
                    actions.add(new SendHardware(new SetPower(0)));
                    actions.add(new StartTimerAction());
                    next = new State(Phase.REDUCING, current.allocation(), 0, true);
                }
            }
            case Grant grant -> {
                if (current.phase() == Phase.WAITING_POWER
                        && grant.steps() == requestedSteps) {
                    actions.add(new SendHardware(new SetPower(grant.steps())));
                    actions.add(new StartTimerAction());
                    next = new State(Phase.CHARGING, grant.steps(), grant.steps(), false);
                }
            }
            case ReducePower reduce -> {
                if (current.phase() == Phase.CHARGING && reduce.target() >= 0
                        && reduce.target() < current.allocation()) {
                    actions.add(new SendHardware(new SetPower(reduce.target())));
                    actions.add(new StartTimerAction());
                    next = new State(Phase.REDUCING, current.allocation(), reduce.target(), false);
                }
            }
            case PowerApplied applied -> {
                if (current.phase() == Phase.CHARGING
                        && applied.steps() == current.target()) {
                    actions.add(new StopTimerAction());
                } else if (current.phase() == Phase.REDUCING
                        && applied.steps() == current.target()) {
                    actions.add(new StopTimerAction());
                    if (current.unplugged() && applied.steps() == 0) {
                        actions.add(new SendCoordinator(new Release(current.allocation())));
                        next = State.initial();
                    } else if (!current.unplugged()
                            && applied.steps() < current.allocation()) {
                        actions.add(new SendCoordinator(new ReductionConfirmed(
                                current.allocation(), applied.steps())));
                        if (applied.steps() == 0) {
                            actions.add(new SendCoordinator(new RequestPower(requestedSteps)));
                            next = new State(Phase.WAITING_POWER, 0, 0, false);
                        } else {
                            next = new State(Phase.CHARGING, applied.steps(), applied.steps(), false);
                        }
                    }
                }
            }
            case HardwareFailure ignored -> {
                if (current.phase() == Phase.WAITING_POWER
                        || current.phase() == Phase.CHARGING
                        || current.phase() == Phase.REDUCING) {
                    actions.add(new SendHardware(new Messages.Alarm()));
                    actions.add(new SendCoordinator(new ChargerFaulted()));
                    next = new State(Phase.FAULT, current.allocation(), current.target(),
                            current.unplugged());
                }
            }
            case Timeout ignored -> {
                if (current.phase() == Phase.CHARGING || current.phase() == Phase.REDUCING) {
                    actions.add(new SendHardware(new Messages.Alarm()));
                    actions.add(new SendCoordinator(new ChargerFaulted()));
                    next = new State(Phase.FAULT, current.allocation(), current.target(),
                            current.unplugged());
                }
            }
        }
        return new Decision(next, actions);
    }

    @Override
    public void run() {
        while (!context.stopped()) {
            try {
                ControllerInput input = nextInput();
                if (input != null) {
                    if (!(input instanceof Grant) && !(input instanceof ReducePower)) {
                        context.log("In(" + bay + ", " + input + ")");
                    }
                    Decision decision = onInput(state, input, requestedSteps);
                    state = decision.state();
                    if (state.phase() == Phase.FAULT) {
                        timerActive = false;
                    }
                    for (Action action : decision.actions()) {
                        execute(action);
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private ControllerInput nextInput() throws InterruptedException {
        if (!timerActive) {
            return inbox.poll(RunContext.POLL.toNanos(), TimeUnit.NANOSECONDS);
        }
        long remaining = deadlineNanos - context.nowNanos();
        if (remaining <= 0) {
            timerActive = false;
            return new Timeout();
        }
        ControllerInput input = inbox.poll(remaining, TimeUnit.NANOSECONDS);
        if (input != null) {
            return input;
        }
        timerActive = false;
        return new Timeout();
    }

    private void execute(Action action) throws InterruptedException {
        switch (action) {
            case SendHardware send -> {
                context.log("Out(" + bay + ", " + send.message() + ")");
                if (!hardwareInbox.offer(send.message(), 1, TimeUnit.SECONDS) && !context.stopped()) {
                    throw new IllegalStateException("charger hardware inbox is full");
                }
            }
            case SendCoordinator send -> {
                context.log("Out(" + bay + ", " + send.message() + ")");
                if (!coordinatorInbox.offer(new FromCharger(bay, send.message()), 1, TimeUnit.SECONDS)
                        && !context.stopped()) {
                    throw new IllegalStateException("coordinator inbox is full");
                }
            }
            case StartTimerAction ignored -> {
                context.log("Out(" + bay + ", StartTimer(" +
                        TimeUnit.NANOSECONDS.toMillis(faultTimeoutNanos) + "))");
                deadlineNanos = context.nowNanos() + faultTimeoutNanos;
                timerActive = true;
            }
            case StopTimerAction ignored -> {
                context.log("Out(" + bay + ", StopTimer)");
                timerActive = false;
            }
        }
    }
}
