package mx.ligamx.predictor.evaluation;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/** Intervalo del 95% para una media. Remuestrea fechas completas, porque sus partidos pueden estar relacionados. */
public final class BlockBootstrap {
    private static final int SAMPLES = 4000;

    public record Interval(double mean, double low, double high) {}

    private BlockBootstrap() {}

    public static Interval mean(double[] values, List<LocalDate> dates, long seed) {
        if (values.length == 0) return new Interval(Double.NaN, Double.NaN, Double.NaN);
        Map<LocalDate, List<Double>> byDate = new TreeMap<>();
        for (int i = 0; i < values.length; i++) {
            byDate.computeIfAbsent(dates.get(i), k -> new ArrayList<>()).add(values[i]);
        }
        List<double[]> blocks = byDate.values().stream()
                .map(l -> l.stream().mapToDouble(Double::doubleValue).toArray()).toList();
        Random rnd = new Random(seed);
        double[] means = new double[SAMPLES];
        for (int s = 0; s < SAMPLES; s++) {
            double sum = 0;
            int n = 0;
            for (int b = 0; b < blocks.size(); b++) {
                double[] block = blocks.get(rnd.nextInt(blocks.size()));
                for (double v : block) sum += v;
                n += block.length;
            }
            means[s] = sum / n;
        }
        Arrays.sort(means);
        return new Interval(Arrays.stream(values).average().orElseThrow(),
                means[(int) (0.025 * SAMPLES)], means[(int) (0.975 * SAMPLES)]);
    }
}
