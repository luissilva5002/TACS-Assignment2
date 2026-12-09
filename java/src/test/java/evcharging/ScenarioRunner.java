package evcharging;

import evcharging.Messages.Bay;
import evcharging.Messages.Entry;
import evcharging.Messages.GridLimit;
import evcharging.Messages.PlugIn;
import evcharging.Messages.Unplug;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The test driver (TEST.md, section 3): reads a scenario file and plays it against the system. */
final class ScenarioRunner {
    static final int SPEED = 10;
    static final Duration ACTUATION_TIME = Duration.ofMillis(100);
    static final Duration SETTLE = Duration.ofMillis(4000);

    private static final Pattern INITIAL = Pattern.compile("initial_limit = (\\d+)");
    private static final Pattern REQUEST = Pattern.compile("request ([AB]) = ([1-9]\\d*)");
    private static final Pattern ACTUATION = Pattern.compile("actuation = (\\d+)");
    private static final Pattern FAULT = Pattern.compile("fault ([AB]) ([1-9]\\d*) (silent|fail)");
    private static final Pattern PLUG = Pattern.compile("(plug|unplug) ([AB]) at (\\d+)");
    private static final Pattern GRID = Pattern.compile("grid_limit (\\d+) at (\\d+)");
    private static final Pattern TIMER = Pattern.compile("StartTimer\\((\\d+)\\)");

    sealed interface Action {
        long at();
    }

    record Plug(long at, Bay bay, boolean in) implements Action {}

    record Limit(long at, int steps) implements Action {}

    record Scenario(int initialLimit, Map<Bay, Integer> request, Duration actuation,
            Map<Bay, ChargerHardware.Fault> faults, List<Action> actions) {}

    private ScenarioRunner() {}

    static Scenario parse(String name, List<String> lines) {
        Optional<Integer> initial = Optional.empty();
        Duration actuation = ACTUATION_TIME;
        Map<Bay, Integer> request = new EnumMap<>(Map.of(Bay.A, 1, Bay.B, 1));
        Map<Bay, ChargerHardware.Fault> faults = new EnumMap<>(Bay.class);
        List<Action> actions = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long lastActionAt = -1;
        for (int i = 0; i < lines.size(); i++) {
            String where = name + ", line " + (i + 1);
            String line = lines.get(i).split("#", 2)[0].strip().replaceAll("\\s+", " ");
            Matcher m;
            if (line.isEmpty()) {
                continue;
            } else if ((m = INITIAL.matcher(line)).matches()) {
                once(seen, "initial_limit", where);
                initial = Optional.of(Integer.parseInt(m.group(1)));
            } else if ((m = REQUEST.matcher(line)).matches()) {
                once(seen, "request " + m.group(1), where);
                request.put(Bay.valueOf(m.group(1)), Integer.parseInt(m.group(2)));
            } else if ((m = ACTUATION.matcher(line)).matches()) {
                once(seen, "actuation", where);
                actuation = Duration.ofMillis(time(m.group(1), where));
            } else if ((m = FAULT.matcher(line)).matches()) {
                once(seen, "fault " + m.group(1), where);
                var kind = m.group(3).equals("silent")
                        ? ChargerHardware.FaultKind.SILENT : ChargerHardware.FaultKind.FAIL;
                faults.put(Bay.valueOf(m.group(1)),
                        new ChargerHardware.Fault(Integer.parseInt(m.group(2)), kind));
            } else if ((m = PLUG.matcher(line)).matches()) {
                actions.add(new Plug(time(m.group(3), where), Bay.valueOf(m.group(2)),
                        m.group(1).equals("plug")));
            } else if ((m = GRID.matcher(line)).matches()) {
                actions.add(new Limit(time(m.group(2), where), Integer.parseInt(m.group(1))));
            } else {
                throw new IllegalArgumentException(where + ": cannot read \"" + line + "\"");
            }
            if (!actions.isEmpty()) {
                long actionAt = actions.getLast().at();
                if (actionAt < lastActionAt) {
                    throw new IllegalArgumentException(where + ": actions must be ordered by time");
                }
                lastActionAt = actionAt;
            }
        }
        if (initial.isEmpty()) {
            throw new IllegalArgumentException(name + ": initial_limit is required");
        }
        return new Scenario(initial.get(), request, actuation, faults, List.copyOf(actions));
    }

    private static void once(Set<String> seen, String setting, String where) {
        if (!seen.add(setting)) {
            throw new IllegalArgumentException(where + ": \"" + setting + "\" appears twice");
        }
    }

    private static long time(String text, String where) {
        long millis = Long.parseLong(text);
        if (millis % SPEED != 0) {
            throw new IllegalArgumentException(where + ": " + millis + " is not a multiple of SPEED");
        }
        return millis;
    }

    /** Runs a scenario SPEED times faster, and returns the log in system time. */
    static List<String> run(Scenario scenario) {
        Map<Bay, ChargerHardware.Config> chargers = new EnumMap<>(Bay.class);
        for (Bay bay : Bay.values()) {
            chargers.put(bay, new ChargerHardware.Config(scenario.actuation().dividedBy(SPEED),
                    Optional.ofNullable(scenario.faults().get(bay))));
        }
        var spec = ChargingSystem.Timing.SPEC;
        var timing = new ChargingSystem.Timing(spec.allocationLimit().dividedBy(SPEED),
                spec.shedLimit().dividedBy(SPEED), spec.faultTimeout().dividedBy(SPEED));
        var settings = new ChargingSystem.Settings(
                scenario.initialLimit(), scenario.request(), chargers);
        RunContext context = new RunContext();
        ChargingSystem system = ChargingSystem.start(timing, settings, context);
        try {
            long last = 0;
            for (Action action : scenario.actions()) {
                waitUntil(context, action.at());
                last = action.at();
                switch (action) {
                    case Plug p -> context.send(system.charger(p.bay()),
                            p.in() ? new PlugIn() : new Unplug());
                    case Limit l -> context.send(system.grid(), new GridLimit(l.steps()));
                }
            }
            waitUntil(context, last + SETTLE.toMillis());
        } finally {
            system.stop();
        }
        return context.entries().stream().map(ScenarioRunner::inSystemTime).toList();
    }

    private static void waitUntil(RunContext context, long systemMillis) {
        long target = Duration.ofMillis(systemMillis).dividedBy(SPEED).toNanos();
        for (long left = target - context.now(); left > 0; left = target - context.now()) {
            LockSupport.parkNanos(left);
        }
    }

    private static String inSystemTime(Entry entry) {
        String text = TIMER.matcher(entry.text()).replaceAll(
                r -> "StartTimer(" + Long.parseLong(r.group(1)) * SPEED + "ms)");
        return text + "  # " + entry.nanos() * SPEED / 1_000_000 + " ms";
    }
}
