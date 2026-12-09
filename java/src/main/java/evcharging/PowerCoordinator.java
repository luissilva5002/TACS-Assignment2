package evcharging;

import evcharging.Messages.Bay;
import evcharging.Messages.ChargerFaulted;
import evcharging.Messages.CoordinatorInput;
import evcharging.Messages.FromCharger;
import evcharging.Messages.GridLimitChanged;
import evcharging.Messages.Grant;
import evcharging.Messages.ReducePower;
import evcharging.Messages.ReductionConfirmed;
import evcharging.Messages.Release;
import evcharging.Messages.RequestPower;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;

/** Sole owner of the grid allocation ledger and pending request FIFO. Implements: P1, P2, P3; M2. */
public final class PowerCoordinator implements Runnable {
    public record Pending(Bay bay, int steps) { }
    public record Reduction(int from, int to) { }

    public record State(int limit, Map<Bay, Integer> allocation, Map<Bay, Reduction> reductions,
            Map<Bay, Boolean> faulted, List<Pending> waiting) {
        public State {
            allocation = Map.copyOf(allocation);
            reductions = Map.copyOf(reductions);
            faulted = Map.copyOf(faulted);
            waiting = List.copyOf(waiting);
        }

        public static State initial(int limit) {
            var allocation = new EnumMap<Bay, Integer>(Bay.class);
            var faulted = new EnumMap<Bay, Boolean>(Bay.class);
            for (Bay bay : Bay.values()) {
                allocation.put(bay, 0);
                faulted.put(bay, false);
            }
            return new State(limit, allocation, Map.of(), faulted, List.of());
        }
    }

    public sealed interface Action permits Log, Send { }
    public record Log(String text) implements Action { }
    public record Send(Bay bay, Messages.ControllerInput message) implements Action { }
    public record Decision(State state, List<Action> actions) {
        public Decision { actions = List.copyOf(actions); }
    }

    private final BlockingQueue<CoordinatorInput> inbox;
    private final Map<Bay, BlockingQueue<Messages.ControllerInput>> controllers;
    private final RunContext context;
    private State state;

    public PowerCoordinator(int initialLimit, BlockingQueue<CoordinatorInput> inbox,
            Map<Bay, BlockingQueue<Messages.ControllerInput>> controllers, RunContext context) {
        if (initialLimit < 0) throw new IllegalArgumentException("initialLimit must be nonnegative");
        this.state = State.initial(initialLimit);
        this.inbox = Objects.requireNonNull(inbox);
        this.controllers = Map.copyOf(controllers);
        this.context = Objects.requireNonNull(context);
    }

    /** Implements: P1, P2, P3; maps one input to state and actions without I/O. */
    public static Decision onInput(State current, CoordinatorInput input) {
        Objects.requireNonNull(current);
        Objects.requireNonNull(input);
        var allocation = copy(current.allocation());
        var reductions = copy(current.reductions());
        var faulted = copy(current.faulted());
        var waiting = new ArrayList<>(current.waiting());
        var actions = new ArrayList<Action>();
        int limit = current.limit();

        if (input instanceof GridLimitChanged change) {
            actions.add(new Log("CoordIn(" + change + ")"));
            if (change.limit() < 0) return new Decision(current, actions);
            limit = change.limit();
            State updated = new State(limit, allocation, reductions, faulted, waiting);
            if (limit < current.limit()) {
                updated = shed(updated, actions);
            } else {
                updated = serve(updated, actions);
            }
            return progress(updated, actions);
        }

        FromCharger from = (FromCharger) input;
        Bay bay = from.bay();
        switch (from.message()) {
            case RequestPower request -> {
                boolean alreadyActive = allocation.get(bay) > 0 || reductions.containsKey(bay)
                        || waiting.stream().anyMatch(pending -> pending.bay() == bay);
                if (faulted.get(bay) || alreadyActive || request.steps() <= 0) {
                    return new Decision(current, List.of());
                }
                Pending pending = new Pending(bay, request.steps());
                State interim = new State(limit, allocation, reductions, faulted, waiting);
                if (waiting.isEmpty() && fits(interim, request.steps())) {
                    return grant(interim, pending, actions);
                }
                waiting.add(pending);
            }
            case Release release -> {
                if (faulted.get(bay) || release.steps() <= 0
                        || release.steps() != allocation.get(bay)
                        || reductions.containsKey(bay)) {
                    return new Decision(current, List.of());
                }
                allocation.put(bay, 0);
                State updated = new State(limit, allocation, reductions, faulted, waiting);
                return progress(serve(updated, actions), actions);
            }
            case ReductionConfirmed confirmed -> {
                Reduction outstanding = reductions.get(bay);
                if (faulted.get(bay) || outstanding == null
                        || outstanding.from() != confirmed.from()
                        || outstanding.to() != confirmed.to()) {
                    return new Decision(current, List.of());
                }
                reductions.remove(bay);
                State updated = new State(limit, allocation, reductions, faulted, waiting);
                int desired = allocation.get(bay);
                if (confirmed.to() > desired) {
                    updated = commandReduction(updated, bay, confirmed.to(), desired, actions);
                }
                updated = shed(updated, actions);
                return progress(serve(updated, actions), actions);
            }
            case ChargerFaulted ignored -> {
                if (faulted.get(bay)) return new Decision(current, List.of());
                faulted.put(bay, true);
                waiting.removeIf(pending -> pending.bay() == bay);
            }
        }
        State unchangedOrUpdated = new State(limit, allocation, reductions, faulted, waiting);
        return progress(unchangedOrUpdated, actions);
    }

    private static Decision grant(State current, Pending pending, List<Action> actions) {
        var allocation = copy(current.allocation());
        allocation.merge(pending.bay(), pending.steps(), Integer::sum);
        actions.add(new Log("CoordOut(Grant(" + pending.bay() + ", " + pending.steps() + "))"));
        actions.add(new Send(pending.bay(), new Grant(pending.steps())));
        return new Decision(new State(current.limit(), allocation, current.reductions(),
                current.faulted(), current.waiting()), actions);
    }

    private static State serve(State current, List<Action> actions) {
        State state = current;
        while (!state.waiting().isEmpty()) {
            Pending head = state.waiting().getFirst();
            if (state.faulted().get(head.bay())) {
                state = withoutHead(state);
                continue;
            }
            if (!fits(state, head.steps())) return state;
            state = withoutHead(state);
            Decision granted = grant(state, head, actions);
            state = granted.state();
        }
        return state;
    }

    private static State withoutHead(State state) {
        return new State(state.limit(), state.allocation(), state.reductions(), state.faulted(),
                state.waiting().subList(1, state.waiting().size()));
    }

    private static State shed(State current, List<Action> actions) {
        var allocation = copy(current.allocation());
        while (total(allocation) > current.limit()) {
            boolean changed = false;
            for (Bay bay : Bay.values()) {
                if (total(allocation) <= current.limit()) break;
                int value = allocation.get(bay);
                if (value <= 0) continue;
                allocation.put(bay, value - 1);
                changed = true;
            }
            if (!changed) return current;
        }

        var reductions = copy(current.reductions());
        for (Bay bay : Bay.values()) {
            int previous = current.allocation().get(bay);
            int target = allocation.get(bay);
            if (target >= previous || reductions.containsKey(bay)) continue;
            reductions.put(bay, new Reduction(previous, target));
            if (!current.faulted().get(bay)) {
                actions.add(new Log("CoordOut(ReducePower(" + bay + ", " + target + "))"));
                actions.add(new Send(bay, new ReducePower(target)));
            }
        }
        return new State(current.limit(), allocation, reductions,
                current.faulted(), current.waiting());
    }

    private static State commandReduction(State current, Bay bay, int from, int target,
            List<Action> actions) {
        var reductions = copy(current.reductions());
        reductions.put(bay, new Reduction(from, target));
        actions.add(new Log("CoordOut(ReducePower(" + bay + ", " + target + "))"));
        actions.add(new Send(bay, new ReducePower(target)));
        return new State(current.limit(), current.allocation(), reductions,
                current.faulted(), current.waiting());
    }

    private static Decision progress(State current, List<Action> actions) {
        State state = shed(current, actions);
        state = serve(state, actions);
        return new Decision(state, actions);
    }

    private static boolean fits(State state, int steps) {
        int reserved = state.reductions().entrySet().stream()
                .mapToInt(entry -> entry.getValue().from()
                        - state.allocation().getOrDefault(entry.getKey(), 0)).sum();
        return total(state.allocation()) + reserved + steps <= state.limit();
    }

    private static int total(Map<Bay, Integer> allocation) {
        return allocation.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static <V> EnumMap<Bay, V> copy(Map<Bay, V> source) {
        var copy = new EnumMap<Bay, V>(Bay.class);
        copy.putAll(source);
        return copy;
    }

    @Override public void run() {
        while (!context.stopped()) {
            context.receive(inbox, RunContext.POLL).ifPresent(input -> {
                Decision decision = onInput(state, input);
                state = decision.state();
                for (Action action : decision.actions()) execute(action);
            });
        }
    }

    private void execute(Action action) {
        switch (action) {
            case Log log -> context.log(log.text());
            case Send send -> context.send(controllers.get(send.bay()), send.message());
        }
    }
}

