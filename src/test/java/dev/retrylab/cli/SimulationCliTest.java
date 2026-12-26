package dev.retrylab.cli;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SimulationCliTest {
    @Test
    void parsedFlagsAreIndependentOfTheArgumentArrayAndReadOnly() {
        String[] args = {"--clients", "4"};
        Map<String, String> flags = SimulationCli.parse(args);
        args[1] = "8";

        assertEquals(Map.of("--clients", "4"), flags);
        assertThrows(UnsupportedOperationException.class, () -> flags.put("--clients", "16"));
    }

    @Test
    void noOutputDirectoryIsDifferentFromAnEmptyPath() {
        assertNull(SimulationCli.outputDirectory(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> SimulationCli.outputDirectory(Map.of("--out", " ")));
    }
}
