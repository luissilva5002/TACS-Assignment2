package evcharging;

import evcharging.Messages.Bay;
import evcharging.Messages.ChargerInput;
import evcharging.Messages.ControllerInput;
import evcharging.Messages.CoordinatorInput;
import evcharging.Messages.GridLimit;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Creates the bounded queues and starts and stops the component threads.
 * Wires ChargerHardware, ChargerController, and GridHardware; PowerCoordinator is still to be added.
 */
public final class ChargingSystem {
    /** The required times of SPEC.md, section 2.2 (D9). */
    public record Timing(Duration allocationLimit, Duration shedLimit, Duration faultTimeout) {
        public static final Timing SPEC = new Timing(
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    /** The start-time settings of SPEC.md, section 3.6. */
    public record Settings(int initialLimit, Map<Bay, Integer> requestSteps,
            Map<Bay, ChargerHardware.Config> chargers) {
        public Settings {
            requestSteps = Map.copyOf(requestSteps);
            chargers = Map.copyOf(chargers);
        }
    }

    private final RunContext context;
    private final Map<Bay, BlockingQueue<ChargerInput>> chargers = new EnumMap<>(Bay.class);
    private final BlockingQueue<GridLimit> grid = RunContext.queue();
    private final List<Thread> threads = new ArrayList<>();
    private final List<Throwable> failures = new CopyOnWriteArrayList<>();

    private ChargingSystem(RunContext context) {
        this.context = context;
    }

    public static ChargingSystem start(Timing timing, Settings settings, RunContext context) {
        ChargingSystem system = new ChargingSystem(context);
        BlockingQueue<CoordinatorInput> coordinator = RunContext.queue();
        Map<Bay, BlockingQueue<ControllerInput>> controllers = new EnumMap<>(Bay.class);
        for (Bay bay : Bay.values()) {
            BlockingQueue<ChargerInput> hardware = RunContext.queue();
            BlockingQueue<ControllerInput> controller = RunContext.queue();
            system.chargers.put(bay, hardware);
            controllers.put(bay, controller);
            system.spawn("hardware-" + bay, new ChargerHardware(
                    settings.chargers().get(bay), hardware, controller, context));
            system.spawn("controller-" + bay, new ChargerController(
                    bay, settings.requestSteps().get(bay), timing.faultTimeout(),
                    context, controller, coordinator, hardware));
        }
        system.spawn("grid", new GridHardware(
                settings.initialLimit(), system.grid, coordinator, context));
        // TODO (Pessoa 1): start PowerCoordinator with "coordinator", "controllers",
        // and settings.initialLimit().
        return system;
    }

    private void spawn(String name, Runnable component) {
        Thread thread = Thread.ofPlatform().name(name)
                .uncaughtExceptionHandler((t, e) -> failures.add(e))
                .start(component);
        threads.add(thread);
    }

    public BlockingQueue<ChargerInput> charger(Bay bay) {
        return chargers.get(bay);
    }

    public BlockingQueue<GridLimit> grid() {
        return grid;
    }

    /** Ends every thread, and reports any that failed. */
    public void stop() {
        context.stop();
        for (Thread thread : threads) {
            try {
                thread.join(Duration.ofSeconds(2));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                throw new IllegalStateException(thread.getName() + " did not stop");
            }
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException("a component failed", failures.getFirst());
        }
    }
}
