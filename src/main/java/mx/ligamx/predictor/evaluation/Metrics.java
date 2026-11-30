package mx.ligamx.predictor.evaluation;

import java.util.ArrayList;
import java.util.List;

/** Métricas 1X2. En todas las de error, un valor menor es mejor. */
public final class Metrics {
    private static final double Z95 = 1.959964;

    public record CalibrationBin(double predicted, double observed, int count) {}

    public record Report(int n, double logLoss, double rps, double brier, double accuracy, double macroF1, double ece,
                         int[][] confusion, List<CalibrationBin> calibration) {}

    private Metrics() {}

    public static double logLoss(double[] p, int y) { return -Math.log(Math.max(1e-15, p[y])); }

    /** Ranked Probability Score: tiene en cuenta el orden local-empate-visitante. */
    public static double rps(double[] p, int y) {
        double c1 = p[0] - (y == 0 ? 1 : 0);
        double c2 = c1 + p[1] - (y == 1 ? 1 : 0);
        return (c1 * c1 + c2 * c2) / 2;
    }

    public static double brier(double[] p, int y) {
        double s = 0;
        for (int c = 0; c < 3; c++) s += Math.pow(p[c] - (c == y ? 1 : 0), 2);
        return s;
    }

    public static int argmax(double[] p) {
        int best = 0;
        for (int c = 1; c < p.length; c++) if (p[c] > p[best]) best = c;
        return best;
    }

    public static double meanLogLoss(double[][] p, int[] y) {
        double s = 0;
        for (int i = 0; i < y.length; i++) s += logLoss(p[i], y[i]);
        return s / y.length;
    }

    public static Report report(double[][] p, int[] y) {
        int n = y.length;
        double ll = 0;
        double rps = 0;
        double brier = 0;
        int hits = 0;
        int[][] conf = new int[3][3];
        int bins = 10;
        double[] sum = new double[bins];
        double[] obs = new double[bins];
        int[] count = new int[bins];
        for (int i = 0; i < n; i++) {
            ll += logLoss(p[i], y[i]);
            rps += rps(p[i], y[i]);
            brier += brier(p[i], y[i]);
            int guess = argmax(p[i]);
            if (guess == y[i]) hits++;
            conf[y[i]][guess]++;
            for (int c = 0; c < 3; c++) {
                int b = Math.min(bins - 1, (int) (p[i][c] * bins));
                sum[b] += p[i][c];
                obs[b] += c == y[i] ? 1 : 0;
                count[b]++;
            }
        }
        double f1 = 0;
        for (int c = 0; c < 3; c++) {
            int tp = conf[c][c];
            int actual = conf[c][0] + conf[c][1] + conf[c][2];
            int predicted = conf[0][c] + conf[1][c] + conf[2][c];
            f1 += actual + predicted == 0 ? 0 : 2.0 * tp / (actual + predicted) / 3;
        }
        double ece = 0;
        List<CalibrationBin> cal = new ArrayList<>();
        for (int b = 0; b < bins; b++) {
            if (count[b] == 0) continue;
            ece += Math.abs(sum[b] - obs[b]) / (3.0 * n);
            cal.add(new CalibrationBin(sum[b] / count[b], obs[b] / count[b], count[b]));
        }
        return new Report(n, ll / n, rps / n, brier / n, (double) hits / n, f1, ece, conf, cal);
    }

    /** Límite inferior del intervalo de Wilson al 95%. */
    public static double wilsonLower(int hits, int n) {
        if (n == 0) return 0;
        double p = (double) hits / n;
        double z2 = Z95 * Z95;
        return (p + z2 / (2 * n) - Z95 * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n))) / (1 + z2 / n);
    }
}
