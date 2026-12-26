package dev.retrylab.export;

import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.RequestBuckets;
import dev.retrylab.server.ServerMode;
import dev.retrylab.simulation.ArrivalSchedule;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.simulation.OutageScenario;
import dev.retrylab.simulation.SimulationMetrics;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.jupiter.api.Assertions.*;

class TimelineSvgTest {
    @Test
    void timelineDoesNotRetainOrExposeMutablePoints() {
        var point = new TimelineSeries.Point(4, 15);
        var points = new ArrayList<>(List.of(point));
        var series = new TimelineSeries(LoadSimulation.Strategy.FIXED, points);
        points.clear();

        assertEquals(List.of(point), series.points());
        assertThrows(UnsupportedOperationException.class, series.points()::clear);
    }

    @Test
    void medianCountsMissingBucketsAsZeroAndPreservesGaps() {
        var summary = SimulationExportTest.summary(LoadSimulation.Strategy.FIXED, List.of(
                run(new RequestBuckets.Bucket(0, 100, 80), new RequestBuckets.Bucket(4, 10, 2)),
                run(new RequestBuckets.Bucket(0, 200, 160), new RequestBuckets.Bucket(9, 8, 0))));
        var series = TimelineSeries.median(summary, 12);
        assertEquals(List.of(
                new TimelineSeries.Point(0, 150), new TimelineSeries.Point(1, 0),
                new TimelineSeries.Point(3, 0), new TimelineSeries.Point(4, 5),
                new TimelineSeries.Point(5, 0), new TimelineSeries.Point(8, 0),
                new TimelineSeries.Point(9, 4), new TimelineSeries.Point(10, 0),
                new TimelineSeries.Point(12, 0)), series.points());
    }

    @Test
    void burstAxisExcludesBucketZeroAndLabelsAllClippedStrategies() throws Exception {
        var fixed = SimulationExportTest.summary(LoadSimulation.Strategy.FIXED, List.of(
                run(new RequestBuckets.Bucket(0, 100, 80), new RequestBuckets.Bucket(1, 10, 0)),
                run(new RequestBuckets.Bucket(0, 200, 180), new RequestBuckets.Bucket(1, 10, 0))));
        var jitter = SimulationExportTest.summary(LoadSimulation.Strategy.JITTER, List.of(
                run(new RequestBuckets.Bucket(0, 80, 50), new RequestBuckets.Bucket(2, 8, 0)),
                run(new RequestBuckets.Bucket(2, 8, 0))));
        var config = new LoadSimulation.Config(100, new ServerMode.Capacity(20, 100, null),
                new RetryPolicy(5, 1000), 100, 42, 2);

        String svg = TimelineSvg.render(config, List.of(fixed, jitter));
        Document doc = xml(svg);
        assertEquals("svg", doc.getDocumentElement().getTagName());
        assertEquals("12", element(doc, "plot").getAttribute("data-y-max"));
        assertEquals("300", element(doc, "plot").getAttribute("data-end-ms"));
        assertEquals(2, doc.getElementsByTagName("polyline").getLength());
        assertTrue(svg.contains("fixed — bucket 0: 150 (clipped)"));
        assertTrue(svg.contains("jitter — bucket 0: 40 (clipped)"));
        assertTrue(svg.contains("RetryLab — burst"));
        assertTrue(svg.contains("Time (ms)"));
        assertTrue(svg.contains("Requests per 100 ms"));
        assertNull(element(doc, "outage-window"));
        assertTrue(element(doc, "legend").getTextContent().contains("fixed"));
        Element firstLine = (Element) doc.getElementsByTagName("polyline").item(0);
        assertTrue(firstLine.getAttribute("points").startsWith("92.00,76.00"));
    }

    @Test
    void outageChartShadesExactWindowAndIncludesBucketZeroOnYAxis() throws Exception {
        var scenario = new OutageScenario(new ArrivalSchedule(10, 1000), new OutageWindow(125, 375));
        var config = new LoadSimulation.Config(10, new ServerMode.Capacity(5, 0, null),
                new RetryPolicy(1, 0), 0, 42, 1, null, null, scenario);
        var summary = SimulationExportTest.summary(LoadSimulation.Strategy.EXPONENTIAL, List.of(
                SimulationMetrics.from(List.of(), List.of(new RequestBuckets.Bucket(0, 20, 0)), scenario, 0)));

        String svg = TimelineSvg.render(config, List.of(summary));
        Document doc = xml(svg);
        assertTrue(svg.contains("RetryLab — outage"));
        assertEquals("24", element(doc, "plot").getAttribute("data-y-max"));
        assertEquals("1000", element(doc, "plot").getAttribute("data-end-ms"));
        Element shade = element(doc, "outage-window");
        assertEquals("125", shade.getAttribute("data-start-ms"));
        assertEquals("375", shade.getAttribute("data-end-ms"));
        assertEquals("199.50", shade.getAttribute("x"));
        assertEquals("215.00", shade.getAttribute("width"));
        assertTrue(!svg.contains("(clipped)"));
    }

    @Test
    void emptyAndBucketZeroOnlyTimelinesHaveValidNonzeroAxes() throws Exception {
        var config = new LoadSimulation.Config(1, new ServerMode.Capacity(1, 0, null),
                new RetryPolicy(1, 0), 0, 42, 1);
        for (var run : List.of(run(), run(new RequestBuckets.Bucket(0, 1, 0)))) {
            String svg = TimelineSvg.render(config, List.of(SimulationExportTest.summary(
                    LoadSimulation.Strategy.JITTER, List.of(run))));
            Document doc = xml(svg);
            assertEquals("1", element(doc, "plot").getAttribute("data-y-max"));
            assertEquals("100", element(doc, "plot").getAttribute("data-end-ms"));
            assertEquals(1, doc.getElementsByTagName("circle").getLength());
            assertTrue(!svg.contains("NaN"));
            assertTrue(!svg.contains("Infinity"));
        }
    }

    private static SimulationMetrics run(RequestBuckets.Bucket... buckets) {
        return SimulationMetrics.from(List.of(), List.of(buckets));
    }

    private static Document xml(String svg) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(svg)));
    }

    private static Element element(Document doc, String id) {
        var nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (id.equals(element.getAttribute("id"))) {
                return element;
            }
        }
        return null;
    }
}
