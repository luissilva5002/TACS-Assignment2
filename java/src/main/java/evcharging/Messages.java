package evcharging;

/** Immutable messages exchanged by the EV charging components (SPEC.md, Table 4). */
public final class Messages {
    private Messages() { }

    public enum Bay { A, B }

    /** Inbox of a ChargerHardware. */
    public sealed interface ChargerInput permits PlugIn, Unplug, SetPower, Alarm { }

    /** Inbox of a ChargerController. */
    public sealed interface ControllerInput permits Connected, Disconnected, Grant,
            ReducePower, PowerApplied, HardwareFailure, Timeout { }

    /** What the coordinator sends to a controller. */
    public sealed interface Command extends ControllerInput permits Grant, ReducePower { }

    /** What a ChargerController does. */
    public sealed interface ControllerOutput permits SetPower, Alarm, RequestPower,
            Release, ReductionConfirmed, ChargerFaulted, StartTimer, StopTimer { }

    /** The outputs addressed to the coordinator. */
    public sealed interface ToCoordinator extends ControllerOutput permits RequestPower,
            Release, ReductionConfirmed, ChargerFaulted { }

    /** Alias kept for compatibility with ChargerController. */
    public sealed interface CoordinatorMessage extends ToCoordinator permits RequestPower,
            Release, ReductionConfirmed, ChargerFaulted { }

    /** Alias kept for compatibility with ChargerController. */
    public sealed interface HardwareCommand extends ChargerInput permits SetPower, Alarm { }

    /** Inbox of the PowerCoordinator. */
    public sealed interface CoordinatorInput permits FromCharger, GridLimitChanged { }

    public record PlugIn() implements ChargerInput { }

    public record Unplug() implements ChargerInput { }

    public record SetPower(int steps) implements HardwareCommand, ControllerOutput {
        @Override public String toString() { return "SetPower(" + steps + ")"; }
    }

    public record Alarm() implements HardwareCommand, ControllerOutput {
        @Override public String toString() { return "Alarm"; }
    }

    public record Connected() implements ControllerInput {
        @Override public String toString() { return "Connected"; }
    }

    public record Disconnected() implements ControllerInput {
        @Override public String toString() { return "Disconnected"; }
    }

    public record Grant(int steps) implements Command {
        @Override public String toString() { return "Grant(" + steps + ")"; }
    }

    public record ReducePower(int target) implements Command {
        @Override public String toString() { return "ReducePower(" + target + ")"; }
    }

    public record PowerApplied(int steps) implements ControllerInput {
        @Override public String toString() { return "PowerApplied(" + steps + ")"; }
    }

    public record HardwareFailure() implements ControllerInput {
        @Override public String toString() { return "HardwareFailure"; }
    }

    public record Timeout() implements ControllerInput {
        @Override public String toString() { return "Timeout"; }
    }

    public record RequestPower(int steps) implements CoordinatorMessage {
        @Override public String toString() { return "RequestPower(" + steps + ")"; }
    }

    public record Release(int steps) implements CoordinatorMessage {
        @Override public String toString() { return "Release(" + steps + ")"; }
    }

    public record ReductionConfirmed(int from, int to) implements CoordinatorMessage {
        @Override public String toString() {
            return "ReductionConfirmed(" + from + ", " + to + ")";
        }
    }

    public record ChargerFaulted() implements CoordinatorMessage {
        @Override public String toString() { return "ChargerFaulted"; }
    }

    public record StartTimer(long millis) implements ControllerOutput {
        @Override public String toString() { return "StartTimer(" + millis + ")"; }
    }

    public record StopTimer() implements ControllerOutput {
        @Override public String toString() { return "StopTimer"; }
    }

    public sealed interface Action permits SendCoordinator, SendHardware,
            StartTimerAction, StopTimerAction { }

    public record SendCoordinator(CoordinatorMessage message) implements Action { }
    public record SendHardware(HardwareCommand message) implements Action { }
    public record StartTimerAction() implements Action { }
    public record StopTimerAction() implements Action { }

    public record FromCharger(Bay bay, ToCoordinator message) implements CoordinatorInput { }

    public record GridLimitChanged(int limit) implements CoordinatorInput {
        @Override public String toString() { return "GridLimitChanged(" + limit + ")"; }
    }

    /** Inbox of the GridHardware: the scenario's new limit. */
    public record GridLimit(int steps) { }

    /** One line of the event log, with its time in nanoseconds since the start. */
    public record Entry(long nanos, String text) {
        public static String in(Bay bay, ControllerInput message) {
            return "In(" + bay + ", " + message + ")";
        }

        public static String out(Bay bay, ControllerOutput message) {
            return "Out(" + bay + ", " + message + ")";
        }

        public static String coordIn(GridLimitChanged message) {
            return "CoordIn(" + message + ")";
        }

        public static String coordOut(Bay bay, Command command) {
            return "CoordOut(" + switch (command) {
                case Grant g -> "Grant(" + bay + ", " + g.steps();
                case ReducePower r -> "ReducePower(" + bay + ", " + r.target();
            } + "))";
        }
    }
}
