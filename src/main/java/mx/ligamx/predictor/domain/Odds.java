package mx.ligamx.predictor.domain;

/** Cuotas decimales 1X2. */
public record Odds(double home, double draw, double away) {
    /** Devuelve null si falta alguna cuota o no es válida (por ejemplo, 0). */
    public static Odds of(Double h, Double d, Double a) {
        return valid(h) && valid(d) && valid(a) ? new Odds(h, d, a) : null;
    }

    private static boolean valid(Double v) { return v != null && Double.isFinite(v) && v > 1.0; }

    /** Probabilidades sin el margen de la casa (normalización proporcional). */
    public double[] fairProbabilities() {
        double s = 1 / home + 1 / draw + 1 / away;
        return new double[] {1 / home / s, 1 / draw / s, 1 / away / s};
    }
}
