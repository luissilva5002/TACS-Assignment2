package evcharging;

import evcharging.Messages.CoordinatorInput;
import evcharging.Messages.GridLimit;
import evcharging.Messages.GridLimitChanged;
import java.util.concurrent.BlockingQueue;

/**
 * Fake grid-limit sensor (SPEC.md, section 3.6, Table 8): reports each change once and in order.
 */
// Implements: D3
public final class GridHardware implements Runnable {
    private final BlockingQueue<GridLimit> inbox;
    private final BlockingQueue<CoordinatorInput> coordinator;
    private final RunContext context;
    private int limit;

    public GridHardware(int initialLimit, BlockingQueue<GridLimit> inbox,
            BlockingQueue<CoordinatorInput> coordinator, RunContext context) {
        this.limit = initialLimit;
        this.inbox = inbox;
        this.coordinator = coordinator;
        this.context = context;
    }

    @Override
    public void run() {
        while (!context.stopped()) {
            context.receive(inbox, RunContext.POLL).ifPresent(this::handle);
        }
    }

    private void handle(GridLimit reading) {
        if (reading.steps() != limit) {
            limit = reading.steps();
            context.send(coordinator, new GridLimitChanged(limit));
        }
    }
}
