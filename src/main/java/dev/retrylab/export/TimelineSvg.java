package dev.retrylab.export;

import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.RequestBuckets;
import dev.retrylab.simulation.LoadSimulation;

import java.util.List;
import java.util.Locale;

/** A dependency-free, self-contained overlay of median request timelines. */
final class TimelineSvg {
    private static final int WIDTH = 1000;
    private static final int HEIGHT = 540;
    private static final int LEFT = 92;
    private static final int TOP = 76;
    private static final int PLOT_WIDTH = 860;
    private static final int PLOT_HEIGHT = 350;
    private static final int BOTTOM = TOP + PLOT_HEIGHT;

    private TimelineSvg() {
    }

    static String render(LoadSimulation.Config config, List<LoadSimulation.StrategySummary> results) {
        long lastObserved = results.stream().flatMap(result -> result.runs().stream())
                .flatMap(run -> run.buckets().stream()).mapToLong(RequestBuckets.Bucket::index)
                .max().orElse(0);
        long endMillis = (lastObserved + 1) * RequestBuckets.BUCKET_MILLIS;
        if (config.outage() != null) {
            // Include the whole scheduled arrival window even if guards blocked all late sends.
            endMillis = Math.max(endMillis, config.outage().schedule().durationMillis());
        }
        long lastBucket = (endMillis - 1) / RequestBuckets.BUCKET_MILLIS;
        List<TimelineSeries> series = results.stream()
                .map(result -> TimelineSeries.median(result, lastBucket)).toList();
        boolean burst = config.outage() == null;
        double peak = series.stream().flatMap(line -> line.points().stream())
                .filter(point -> !burst || point.bucketIndex() > 0)
                .mapToDouble(TimelineSeries.Point::received).max().orElse(0);
        // Bucket zero can hide the retry waves in a burst; keep the actual values in the legend.
        double yMax = Math.max(1, Math.ceil(1.2 * peak));

        String scenario = SimulationCsv.scenario(config);
        StringBuilder svg = new StringBuilder();
        append(svg, "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"%d\" height=\"%d\" viewBox=\"0 0 %d %d\" role=\"img\" aria-labelledby=\"chart-title chart-desc\">\n",
                WIDTH, HEIGHT, WIDTH, HEIGHT);
        append(svg, "<title id=\"chart-title\">RetryLab — %s: requests per bucket</title>\n", scenario);
        svg.append("<desc id=\"chart-desc\">Median received requests across repeated runs in 100 ms buckets. "
                + "Missing buckets count as zero. In burst mode, bucket zero may be clipped and labeled.</desc>\n");
        svg.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n"
                + "<g font-family=\"system-ui, sans-serif\" fill=\"#172033\" font-size=\"13\">\n");
        append(svg, "<text x=\"%d\" y=\"30\" font-size=\"22\" font-weight=\"bold\">RetryLab — %s</text>\n", LEFT, scenario);
        append(svg, "<text x=\"%d\" y=\"53\" fill=\"#526078\">Median requests per bucket · %d run(s)%s</text>\n",
                LEFT, config.runs(), burst ? " · y-axis fitted to buckets after 0" : "");
        append(svg, "<g id=\"plot\" data-y-max=\"%s\" data-end-ms=\"%d\">\n", number(yMax), endMillis);

        if (!burst) {
            OutageWindow window = config.outage().window();
            double startX = x(window.startMillis(), endMillis);
            double endX = x(window.endMillis(), endMillis);
            append(svg, "<rect id=\"outage-window\" x=\"%.2f\" y=\"%d\" width=\"%.2f\" height=\"%d\" fill=\"#fce4d6\" data-start-ms=\"%d\" data-end-ms=\"%d\"/>\n",
                    startX, TOP, endX - startX, PLOT_HEIGHT, window.startMillis(), window.endMillis());
            append(svg, "<text x=\"%.2f\" y=\"%d\" text-anchor=\"middle\" fill=\"#9a3412\">Outage</text>\n",
                    (startX + endX) / 2, TOP - 7);
        }

        axes(svg, endMillis, yMax);
        for (TimelineSeries line : series) {
            drawLine(svg, line, endMillis, yMax);
        }
        svg.append("</g>\n");
        legend(svg, series, yMax);
        svg.append("</g>\n</svg>\n");
        return svg.toString();
    }

    private static void axes(StringBuilder svg, long endMillis, double yMax) {
        for (int i = 0; i <= 5; i++) {
            double value = yMax * i / 5;
            double lineY = y(value, yMax);
            append(svg, "<line x1=\"%d\" y1=\"%.2f\" x2=\"%d\" y2=\"%.2f\" stroke=\"#dce2ea\"/>\n",
                    LEFT, lineY, LEFT + PLOT_WIDTH, lineY);
            append(svg, "<text x=\"%d\" y=\"%.2f\" text-anchor=\"end\">%s</text>\n",
                    LEFT - 9, lineY + 4, number(value));
            long millis = Math.round(endMillis * (i / 5.0));
            double tickX = x(millis, endMillis);
            append(svg, "<line x1=\"%.2f\" y1=\"%d\" x2=\"%.2f\" y2=\"%d\" stroke=\"#64748b\"/>\n",
                    tickX, BOTTOM, tickX, BOTTOM + 5);
            append(svg, "<text x=\"%.2f\" y=\"%d\" text-anchor=\"middle\">%d</text>\n",
                    tickX, BOTTOM + 22, millis);
        }
        append(svg, "<path d=\"M%d %d V%d H%d\" fill=\"none\" stroke=\"#64748b\"/>\n",
                LEFT, TOP, BOTTOM, LEFT + PLOT_WIDTH);
        append(svg, "<text x=\"%d\" y=\"%d\" text-anchor=\"middle\" font-weight=\"bold\">Time (ms)</text>\n",
                LEFT + PLOT_WIDTH / 2, BOTTOM + 46);
        append(svg, "<text transform=\"translate(22 %d) rotate(-90)\" text-anchor=\"middle\" font-weight=\"bold\">Requests per 100 ms</text>\n",
                TOP + PLOT_HEIGHT / 2);
    }

    private static void drawLine(StringBuilder svg, TimelineSeries line, long endMillis, double yMax) {
        StringBuilder coordinates = new StringBuilder();
        for (TimelineSeries.Point point : line.points()) {
            append(coordinates, "%.2f,%.2f ", x(point.bucketIndex() * RequestBuckets.BUCKET_MILLIS, endMillis),
                    y(Math.min(point.received(), yMax), yMax));
        }
        String color = color(line.strategy());
        String name = SimulationCsv.name(line.strategy());
        append(svg, "<polyline data-strategy=\"%s\" points=\"%s\" fill=\"none\" stroke=\"%s\" stroke-width=\"2.5\" stroke-linejoin=\"round\"/>\n",
                name, coordinates.toString().trim(), color);
        double first = line.points().getFirst().received();
        // A marker also makes a single-bucket run visible.
        append(svg, "<circle cx=\"%d\" cy=\"%.2f\" r=\"3.5\" fill=\"%s\" data-bucket-zero=\"%s\"/>\n",
                LEFT, y(Math.min(first, yMax), yMax), color, number(first));
    }

    private static void legend(StringBuilder svg, List<TimelineSeries> series, double yMax) {
        svg.append("<g id=\"legend\">\n");
        for (int i = 0; i < series.size(); i++) {
            TimelineSeries line = series.get(i);
            int legendX = LEFT + 285 * i;
            int legendY = BOTTOM + 76;
            double first = line.points().getFirst().received();
            append(svg, "<line x1=\"%d\" y1=\"%d\" x2=\"%d\" y2=\"%d\" stroke=\"%s\" stroke-width=\"3\"/>\n",
                    legendX, legendY - 4, legendX + 22, legendY - 4, color(line.strategy()));
            String clipped = first > yMax ? " — bucket 0: " + number(first) + " (clipped)" : "";
            append(svg, "<text x=\"%d\" y=\"%d\">%s%s</text>\n", legendX + 29, legendY,
                    SimulationCsv.name(line.strategy()), clipped);
        }
        svg.append("</g>\n");
    }

    private static double x(long millis, long endMillis) {
        return LEFT + PLOT_WIDTH * ((double) millis / endMillis);
    }

    private static double y(double received, double max) {
        return BOTTOM - PLOT_HEIGHT * received / max;
    }

    private static String color(LoadSimulation.Strategy strategy) {
        return switch (strategy) {
            case FIXED -> "#b45309";
            case EXPONENTIAL -> "#2563eb";
            case JITTER -> "#047857";
        };
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, value == Math.rint(value) ? "%.0f" : "%.1f", value);
    }

    private static void append(StringBuilder output, String format, Object... args) {
        output.append(String.format(Locale.ROOT, format, args));
    }
}
