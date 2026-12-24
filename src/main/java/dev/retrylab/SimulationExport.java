package dev.retrylab;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Writes the report from completed runs, without rerunning the experiment. */
final class SimulationExport {
    private SimulationExport() {
    }

    static void write(Path directory, LoadSimulation.Config config,
                      List<LoadSimulation.StrategySummary> results, String[] args) throws IOException {
        Files.createDirectories(directory);
        write(directory, "summary.csv", SimulationCsv.summary(config, results));
        write(directory, "runs.csv", SimulationCsv.runs(config, results));
        write(directory, "timeline.csv", SimulationCsv.timeline(config, results));
        write(directory, "timeline.svg", TimelineSvg.render(config, results));
        write(directory, "config.txt", configuration(config, args));
    }

    static String configuration(LoadSimulation.Config config, String[] args) {
        StringBuilder output = new StringBuilder("command=java -jar target/retrylab.jar simulate");
        // Quote each original argument for POSIX shells, including paths with spaces or apostrophes.
        for (String arg : args) {
            output.append(" '").append(arg.replace("'", "'\"'\"'")).append("'");
        }
        return output.append("\nscenario=").append(SimulationCsv.scenario(config))
                .append("\nseed=").append(config.seed())
                .append("\nruns=").append(config.runs()).append('\n').toString();
    }

    private static void write(Path directory, String file, String content) throws IOException {
        // writeString creates missing files and truncates existing files of the same name.
        Files.writeString(directory.resolve(file), content, StandardCharsets.UTF_8);
    }
}
