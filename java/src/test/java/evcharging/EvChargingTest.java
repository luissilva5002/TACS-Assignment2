package evcharging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The system test (TEST.md, section 3): every scenario file, P1 and tracecheck. */
class EvChargingTest {
    private static final Path SCENARIOS = Path.of("..", "scenarios");
    private static final Path TRACECHECK = Path.of("..", "tracecheck", "tracecheck.py");
    private static final Path OUTPUT = Path.of("target", "scenarios");
    private static final int SLACK = 500;
    private static final int RACE_REPEAT = 10;

    private static final Pattern LIMIT = Pattern.compile("CoordIn\\(GridLimitChanged\\((\\d+)\\)\\)");
    private static final Pattern GRANT = Pattern.compile("CoordOut\\(Grant\\(([AB]), (\\d+)\\)\\)");
    private static final Pattern REDUCE = Pattern.compile("CoordOut\\(ReducePower\\(([AB]), (\\d+)\\)\\)");
    private static final Pattern RELEASE = Pattern.compile("Out\\(([AB]), Release\\((\\d+)\\)\\)");

    @Test
    void everyScenarioFile() throws IOException, InterruptedException {
        List<Path> files;
        try (Stream<Path> all = Files.list(SCENARIOS)) {
            files = all.filter(p -> {
                String name = p.getFileName().toString();
                return name.endsWith(".txt") && !name.endsWith(".expected.txt");
            }).sorted().toList();
        }
        assertFalse(files.isEmpty(), "no scenario in " + SCENARIOS.toAbsolutePath());
        Files.createDirectories(OUTPUT);
        List<String> failures = new ArrayList<>();
        for (Path file : files) {
            check(file).ifPresent(failures::add);
        }
        assertEquals("", String.join("\n", failures));
    }

    /** Runs one scenario, possibly several times; stops at its first failure. */
    private static Optional<String> check(Path file) throws IOException, InterruptedException {
        String name = file.getFileName().toString().replaceFirst("\\.txt$", "");
        var scenario = ScenarioRunner.parse(name, Files.readAllLines(file));
        Path expected = file.resolveSibling(name + ".expected.txt");
        boolean alternatives = Files.exists(expected) && Files.readAllLines(expected).stream()
                .anyMatch(line -> line.split("#", 2)[0].strip().equals("or"));
        String repeat = System.getenv("REPEAT");
        int runs = repeat != null ? Integer.parseInt(repeat) : alternatives ? RACE_REPEAT : 1;

        for (int run = 1; run <= runs; run++) {
            List<String> log = ScenarioRunner.run(scenario);
            Path actual = OUTPUT.resolve(name + ".actual.txt");
            Files.write(actual, log);
            Optional<String> unsafe = p1Violation(scenario.initialLimit(), log);
            if (unsafe.isPresent()) {
                return Optional.of(name + ", run " + run + ": P1, " + unsafe.get());
            }
            if (Files.exists(expected)) {
                String python = Optional.ofNullable(System.getenv("PYTHON")).orElse("python3");
                Process process = new ProcessBuilder(python, TRACECHECK.toString(),
                        expected.toString(), actual.toString(), "--slack", Integer.toString(SLACK))
                        .redirectErrorStream(true).start();
                String report = new String(
                        process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int code = process.waitFor();
                System.out.print("run " + run + ": " + report);
                if (code != 0) {
                    return Optional.of(name + ", run " + run + ": " + report);
                }
            }
        }
        return Optional.empty();
    }

    /** Replays every allocation change, including the atomic ledger revocation on a limit drop. */
    // Verifies: P1
    static Optional<String> p1Violation(int initialLimit, List<String> log) {
        int limit = initialLimit;
        Map<String, Integer> ledger = new HashMap<>(Map.of("A", 0, "B", 0));
        for (String line : log) {
            String text = line.split("#", 2)[0].strip();
            Matcher m;
            if ((m = LIMIT.matcher(text)).matches()) {
                limit = Integer.parseInt(m.group(1));
                revokeToLimit(ledger, limit);
                Optional<String> violation = checkLedger(ledger, limit, line);
                if (violation.isPresent()) return violation;
            } else if ((m = REDUCE.matcher(text)).matches()) {
                String bay = m.group(1);
                int target = Integer.parseInt(m.group(2));
                ledger.compute(bay, (ignored, current) -> Math.min(current, target));
                Optional<String> violation = checkLedger(ledger, limit, line);
                if (violation.isPresent()) return violation;
            } else if ((m = RELEASE.matcher(text)).matches()) {
                String bay = m.group(1);
                int released = Integer.parseInt(m.group(2));
                int current = ledger.get(bay);
                if (released > current) {
                    return Optional.of("released " + released + " steps from " + bay
                            + " with only " + current + " allocated: " + line);
                }
                ledger.put(bay, current - released);
                Optional<String> violation = checkLedger(ledger, limit, line);
                if (violation.isPresent()) return violation;
            } else if ((m = GRANT.matcher(text)).matches()) {
                ledger.merge(m.group(1), Integer.parseInt(m.group(2)), Integer::sum);
                Optional<String> violation = checkLedger(ledger, limit, line);
                if (violation.isPresent()) return violation;
            }
        }
        return checkLedger(ledger, limit, "end of log");
    }

    /** Implements the spec's immediate A-then-B round-robin ledger revocation on T13. */
    private static void revokeToLimit(Map<String, Integer> ledger, int limit) {
        while (total(ledger) > limit) {
            for (String bay : List.of("A", "B")) {
                if (total(ledger) <= limit) break;
                int allocation = ledger.get(bay);
                if (allocation > 0) ledger.put(bay, allocation - 1);
            }
        }
    }

    private static Optional<String> checkLedger(Map<String, Integer> ledger, int limit, String event) {
        int allocated = total(ledger);
        if (ledger.values().stream().anyMatch(value -> value < 0)) {
            return Optional.of("negative allocation in " + ledger + " at " + event);
        }
        return allocated > limit
                ? Optional.of(allocated + " steps allocated, limit " + limit + " at " + event)
                : Optional.empty();
    }

    private static int total(Map<String, Integer> ledger) {
        return ledger.values().stream().mapToInt(Integer::intValue).sum();
    }
}
