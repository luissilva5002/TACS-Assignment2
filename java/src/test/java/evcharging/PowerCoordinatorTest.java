package evcharging;

import static evcharging.Messages.Bay.A;
import static evcharging.Messages.Bay.B;
import static org.junit.jupiter.api.Assertions.assertEquals;

import evcharging.Messages.FromCharger;
import evcharging.Messages.GridLimitChanged;
import evcharging.Messages.ReductionConfirmed;
import evcharging.Messages.RequestPower;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Coordinator regressions for repeated limit drops during asynchronous shedding. */
class PowerCoordinatorTest {
    @Test
    // Verifies: M2 T13/T15; a multi-step ledger reduction uses one command per charger.
    void largeLimitDropBatchesEachChargersTarget() {
        PowerCoordinator.State state = PowerCoordinator.State.initial(8);
        state = input(state, new FromCharger(A, new RequestPower(4))).state();
        state = input(state, new FromCharger(B, new RequestPower(4))).state();

        PowerCoordinator.Decision decision = input(state, new GridLimitChanged(2));

        assertEquals(2, total(decision.state()));
        assertEquals(1, decision.state().allocation().get(A));
        assertEquals(1, decision.state().allocation().get(B));
        assertEquals(List.of(
                        "CoordIn(GridLimitChanged(2))",
                        "CoordOut(ReducePower(A, 1))",
                        "CoordOut(ReducePower(B, 1))"),
                decision.actions().stream()
                        .filter(PowerCoordinator.Log.class::isInstance)
                        .map(PowerCoordinator.Log.class::cast)
                        .map(PowerCoordinator.Log::text)
                        .collect(Collectors.toList()));
    }

    @Test
    // Verifies: M2 T12, T13, T15; P1 and P3.
    void repeatedLimitDropRevisesLedgerAndQueuesFollowupReduction() {
        PowerCoordinator.State state = PowerCoordinator.State.initial(4);
        state = input(state, new FromCharger(A, new RequestPower(2))).state();
        state = input(state, new FromCharger(B, new RequestPower(2))).state();

        PowerCoordinator.Decision firstDrop = input(state, new GridLimitChanged(2));
        state = firstDrop.state();
        assertEquals(2, total(state));
        assertEquals(new PowerCoordinator.Reduction(2, 1), state.reductions().get(A));
        assertEquals(new PowerCoordinator.Reduction(2, 1), state.reductions().get(B));

        PowerCoordinator.Decision secondDrop = input(state, new GridLimitChanged(1));
        state = secondDrop.state();
        assertEquals(1, total(state));
        assertEquals(0, state.allocation().get(A));
        assertEquals(1, state.allocation().get(B));
        assertEquals(new PowerCoordinator.Reduction(2, 1), state.reductions().get(A));

        PowerCoordinator.Decision acknowledgement = input(state,
                new FromCharger(A, new ReductionConfirmed(2, 1)));
        assertEquals(new PowerCoordinator.Reduction(1, 0), acknowledgement.state()
                .reductions().get(A));
        assertEquals(List.of(
                new PowerCoordinator.Log("CoordOut(ReducePower(A, 0))"),
                new PowerCoordinator.Send(A, new Messages.ReducePower(0))),
                acknowledgement.actions());
        assertEquals(1, total(acknowledgement.state()));
    }

    private static PowerCoordinator.Decision input(PowerCoordinator.State state,
            Messages.CoordinatorInput input) {
        return PowerCoordinator.onInput(state, input);
    }

    private static int total(PowerCoordinator.State state) {
        return state.allocation().values().stream().mapToInt(Integer::intValue).sum();
    }

    @Test
    void unconfirmedCapacityIsNotGranted() {
        PowerCoordinator.State state = PowerCoordinator.State.initial(2);
        state = input(state, new FromCharger(A, new RequestPower(2))).state();
        state = input(state, new GridLimitChanged(1)).state();
        state = input(state, new GridLimitChanged(2)).state();

        PowerCoordinator.Decision request = input(state, new FromCharger(B, new RequestPower(1)));
        assertEquals(List.of(), request.actions());

        PowerCoordinator.Decision confirmed = input(request.state(),
                new FromCharger(A, new ReductionConfirmed(2, 1)));
        assertEquals(List.of(
                        new PowerCoordinator.Log("CoordOut(Grant(B, 1))"),
                        new PowerCoordinator.Send(B, new Messages.Grant(1))),
                confirmed.actions());
    }
}
