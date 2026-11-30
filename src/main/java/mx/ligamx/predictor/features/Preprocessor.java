package mx.ligamx.predictor.features;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Imputación, escalado y rangos. Se ajusta solo con las filas de entrenamiento y después se guarda con el modelo.
 *
 * @param bins true = columnas 0/1 por rango (Naive Bayes); false = variables estandarizadas
 */
public record Preprocessor(List<String> names, double[] median, double[] mean, double[] sd, boolean[] flagged,
                           double[][] edges, boolean bins) {
    private static final int BIN_COUNT = 5;

    public static Preprocessor fit(List<Map<String, Double>> rows, List<String> names, boolean bins) {
        int n = names.size();
        double[] median = new double[n];
        double[] mean = new double[n];
        double[] sd = new double[n];
        boolean[] flagged = new boolean[n];
        double[][] edges = new double[n][];
        for (int j = 0; j < n; j++) {
            String name = names.get(j);
            double[] v = rows.stream().mapToDouble(r -> r.get(name)).filter(Double::isFinite).sorted().toArray();
            flagged[j] = v.length < rows.size();
            median[j] = v.length == 0 ? 0 : v[v.length / 2];
            double med = median[j];
            double[] all = rows.stream().mapToDouble(r -> Double.isFinite(r.get(name)) ? r.get(name) : med).toArray();
            mean[j] = Arrays.stream(all).average().orElse(0);
            double m = mean[j];
            double var = Arrays.stream(all).map(x -> (x - m) * (x - m)).average().orElse(0);
            sd[j] = var > 1e-12 ? Math.sqrt(var) : 1;
            edges[j] = bins ? quantiles(v) : new double[0];
        }
        return new Preprocessor(List.copyOf(names), median, mean, sd, flagged, edges, bins);
    }

    /** Cortes sin repetir: una variable 0/1 produce un solo corte. */
    private static double[] quantiles(double[] sorted) {
        List<Double> out = new ArrayList<>();
        for (int q = 1; q < BIN_COUNT && sorted.length > 0; q++) {
            double e = sorted[Math.min(sorted.length - 1, q * sorted.length / BIN_COUNT)];
            if (e > sorted[0] && (out.isEmpty() || e > out.get(out.size() - 1))) out.add(e);
        }
        if (out.isEmpty() && sorted.length > 0 && sorted[sorted.length - 1] > sorted[0]) {
            out.add(sorted[sorted.length - 1]);
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** Mapa ordenado por nombre, como requiere Tribuo. */
    public TreeMap<String, Double> transform(Map<String, Double> row) {
        TreeMap<String, Double> out = new TreeMap<>();
        for (int j = 0; j < names.size(); j++) {
            String name = names.get(j);
            Double value = row.get(name);
            if (value == null) throw new IllegalArgumentException("Falta la variable " + name);
            boolean missing = !Double.isFinite(value);
            if (bins) {
                int bin = 0;
                while (!missing && bin < edges[j].length && value >= edges[j][bin]) bin++;
                out.put(name + (missing ? "#missing" : "#" + bin), 1.0);
            } else {
                out.put(name, ((missing ? median[j] : value) - mean[j]) / sd[j]);
                if (flagged[j]) out.put(name + "#missing", missing ? 1.0 : 0.0);
            }
        }
        return out;
    }
}
