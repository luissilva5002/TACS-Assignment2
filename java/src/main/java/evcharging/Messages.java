package evcharging;

/** Immutable messages exchanged by the EV charging components. */
public final class Messages {
    private Messages() { }

    public enum Bay { A, B }

    public sealed interface ControllerInput permits Connected, Disconnected, Grant,
            ReducePower, PowerApplied, HardwareFailure, Timeout { }

    public record Connected() implements ControllerInput {
        @Override public String toString() { return "Connected"; }
    }
    public record Disconnected() implements ControllerInput {
        @Override public String toString() { return "Disconnected"; }
    }
    public record Grant(int steps) implements ControllerInput {
        @Override public String toString() { return "Grant(" + steps + ")"; }
    }
    public record ReducePower(int target) implements ControllerInput {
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

    public sealed interface CoordinatorMessage permits RequestPower, Release,
            ReductionConfirmed, ChargerFaulted { }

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

    public sealed interface HardwareCommand permits SetPower, Alarm { }

    public record SetPower(int steps) implements HardwareCommand {
        @Override public String toString() { return "SetPower(" + steps + ")"; }
    }
    public record Alarm() implements HardwareCommand {
        @Override public String toString() { return "Alarm"; }
    }

    public sealed interface Action permits SendCoordinator, SendHardware,
            StartTimer, StopTimer { }

    public record SendCoordinator(CoordinatorMessage message) implements Action { }
    public record SendHardware(HardwareCommand message) implements Action { }
    public record StartTimer() implements Action { }
    public record StopTimer() implements Action { }
}
