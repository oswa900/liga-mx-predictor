package mx.ligamx.predictor.model;

import java.util.function.BiPredicate;

/** Probabilidad de cada marcador. La última fila y columna acumulan los marcadores más altos. */
public final class ScoreMatrix {
    public static final int MAX = 12;
    private final double[][] p;

    private ScoreMatrix(double[][] p) { this.p = p; }

    /** Poisson con la corrección de Dixon-Coles para marcadores bajos. */
    public static ScoreMatrix dixonColes(double lambda, double mu, double rho) {
        double[] h = poisson(lambda);
        double[] a = poisson(mu);
        double[][] m = new double[MAX + 1][MAX + 1];
        double sum = 0;
        for (int i = 0; i <= MAX; i++) {
            for (int j = 0; j <= MAX; j++) {
                m[i][j] = h[i] * a[j] * tau(i, j, lambda, mu, rho);
                sum += m[i][j];
            }
        }
        for (double[] row : m) for (int j = 0; j < row.length; j++) row[j] /= sum;
        return new ScoreMatrix(m);
    }

    static double tau(int i, int j, double lambda, double mu, double rho) {
        if (i > 1 || j > 1) return 1;
        double t = i == 0 && j == 0 ? 1 - lambda * mu * rho
                : i == 0 ? 1 + lambda * rho
                : j == 0 ? 1 + mu * rho : 1 - rho;
        return Math.max(1e-6, t);
    }

    /** El último elemento incluye P(X ≥ MAX), para no perder masa. */
    private static double[] poisson(double rate) {
        double[] out = new double[MAX + 1];
        double v = Math.exp(-rate);
        double acc = 0;
        for (int k = 0; k < MAX; k++) {
            out[k] = v;
            acc += v;
            v *= rate / (k + 1);
        }
        out[MAX] = Math.max(0, 1 - acc);
        return out;
    }

    /** Ajusta cada zona (local, empate, visitante) para que sume exactamente el 1X2 indicado. */
    public ScoreMatrix withOutcome(double[] target) {
        double[] now = outcome();
        double[][] m = new double[MAX + 1][MAX + 1];
        for (int i = 0; i <= MAX; i++) {
            for (int j = 0; j <= MAX; j++) {
                int z = i > j ? 0 : i == j ? 1 : 2;
                m[i][j] = now[z] > 0 ? p[i][j] * target[z] / now[z] : 0;
            }
        }
        return new ScoreMatrix(m);
    }

    public double[] outcome() {
        return new double[] {sum((i, j) -> i > j), sum((i, j) -> i.equals(j)), sum((i, j) -> i < j)};
    }

    public double sum(BiPredicate<Integer, Integer> filter) {
        double s = 0;
        for (int i = 0; i <= MAX; i++) for (int j = 0; j <= MAX; j++) if (filter.test(i, j)) s += p[i][j];
        return s;
    }

    public double over(double line) { return sum((i, j) -> i + j > line); }

    public double bothScore() { return sum((i, j) -> i > 0 && j > 0); }

    public double get(int home, int away) { return p[Math.min(MAX, home)][Math.min(MAX, away)]; }

    public double expectedHome() {
        double s = 0;
        for (int i = 0; i <= MAX; i++) for (int j = 0; j <= MAX; j++) s += i * p[i][j];
        return s;
    }

    public double expectedAway() {
        double s = 0;
        for (int i = 0; i <= MAX; i++) for (int j = 0; j <= MAX; j++) s += j * p[i][j];
        return s;
    }
}
