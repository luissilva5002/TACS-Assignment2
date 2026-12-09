package evcharging;

import evcharging.Messages.Alarm;
import evcharging.Messages.ChargerInput;
import evcharging.Messages.Connected;
import evcharging.Messages.ControllerInput;
import evcharging.Messages.Disconnected;
import evcharging.Messages.HardwareFailure;
import evcharging.Messages.PlugIn;
import evcharging.Messages.PowerApplied;
import evcharging.Messages.SetPower;
import evcharging.Messages.Unplug;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;

/**
 * Fake driver of one bay (SPEC.md, section 3.6, Table 7): connection sensor and power actuator.
 * It decides nothing for the controller and logs nothing.
 */
// Implements: D3
public final class ChargerHardware implements Runnable {
    public enum FaultKind { SILENT, FAIL }

    /** The fault of a run: what happens to the {@code command}-th SetPower, counted from 1. */
    public record Fault(int command, FaultKind kind) {}

    public record Config(Duration actuation, Optional<Fault> fault) {}

    /** The reply to the latest SetPower, due at {@code deadline} (RunContext.now). */
    private record Pending(long deadline, ControllerInput reply) {}

    private final Config config;
    private final BlockingQueue<ChargerInput> inbox;
    private final BlockingQueue<ControllerInput> controller;
    private final RunContext context;
    private boolean occupied;
    private int commands;
    private Optional<Pending> pending = Optional.empty();

    public ChargerHardware(Config config, BlockingQueue<ChargerInput> inbox,
            BlockingQueue<ControllerInput> controller, RunContext context) {
        this.config = config;
        this.inbox = inbox;
        this.controller = controller;
        this.context = context;
    }

    @Override
    public void run() {
        while (!context.stopped()) {
            var input = context.receive(inbox, waitTime());
            completeIfDue();
            input.ifPresent(this::handle);
            completeIfDue();
        }
    }

    /** A completed actuation must be reported before a later command replaces it. */
    private void completeIfDue() {
        if (pending.isPresent() && context.now() >= pending.get().deadline()) {
            Pending completed = pending.get();
            pending = Optional.empty();
            context.send(controller, completed.reply());
        }
    }

    /** Until the next reply is due, but never longer than POLL, to see the stop flag. */
    private Duration waitTime() {
        long poll = RunContext.POLL.toNanos();
        long wait = pending.map(p -> Math.clamp(p.deadline() - context.now(), 0L, poll)).orElse(poll);
        return Duration.ofNanos(wait);
    }

    private void handle(ChargerInput message) {
        switch (message) {
            case PlugIn plug -> {
                if (!occupied) {
                    occupied = true;
                    context.send(controller, new Connected());
                }
            }
            case Unplug unplug -> {
                if (occupied) {
                    occupied = false;
                    context.send(controller, new Disconnected());
                }
            }
            case SetPower set -> actuate(set.steps());
            case Alarm alarm -> { } // already in the log, as the controller's output
        }
    }

    /** A new command replaces the pending one, which is then never confirmed. */
    // Implements: E1
    private void actuate(int steps) {
        commands++;
        long deadline = context.now() + config.actuation().toNanos();
        Optional<FaultKind> fault = config.fault()
                .filter(f -> f.command() == commands)
                .map(Fault::kind);
        if (fault.isEmpty()) {
            pending = Optional.of(new Pending(deadline, new PowerApplied(steps)));
        } else {
            pending = switch (fault.get()) {
                case SILENT -> Optional.empty();
                case FAIL -> Optional.of(new Pending(deadline, new HardwareFailure()));
            };
        }
    }
}
