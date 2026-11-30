package mx.ligamx.predictor.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Configuración de un modelo.
 *
 * @param years     años de historial; 0 = todo (desde 2012)
 * @param halfLife  años en los que el peso baja a la mitad; 0 = sin pesos
 * @param p1        hiperparámetro principal (depende del algoritmo)
 * @param p2        segundo hiperparámetro
 */
public record ModelSpec(Algorithm algorithm, String features, double years, double halfLife, double p1, double p2) {
    /** Ordenados del más simple al más complejo: se usa para desempatar. */
    public enum Algorithm {
        FREQUENCY("Frecuencia histórica"), ELO("Elo + logística"), DIXON_COLES("Dixon-Coles MAP"),
        NAIVE_BAYES("Naive Bayes"), LOGISTIC("Regresión logística"), KNN("KNN"),
        RANDOM_FOREST("Random Forest"), XGBOOST("XGBoost");

        public final String label;

        Algorithm(String label) { this.label = label; }

        /** KNN y Random Forest de Tribuo ignoran los pesos: en ellos solo se prueba limitar el periodo. */
        public boolean usesWeights() { return this != KNN && this != RANDOM_FOREST && this != DIXON_COLES; }
    }

    /** Conjuntos de variables, de menor a mayor. */
    public static final List<String> FEATURE_SETS = List.of("strength", "form", "full", "full_extra");

    public static List<String> select(String set, Set<String> available) {
        return available.stream().filter(n -> switch (set) {
            case "elo" -> n.equals("elo_diff");
            case "strength" -> strength(n);
            case "form" -> strength(n) || n.startsWith("form_") || n.startsWith("venue_");
            case "full" -> !n.startsWith("extra_");
            case "full_extra" -> true;
            default -> throw new IllegalArgumentException(set);
        }).sorted().toList();
    }

    private static boolean strength(String n) {
        return n.startsWith("elo_") || n.startsWith("dc_") || n.startsWith("stage_");
    }

    public LocalDate historyStart(LocalDate asOf) {
        return years == 0 ? LocalDate.MIN : asOf.minusDays(Math.round(years * 365.25));
    }

    /** Búsqueda pequeña; se evalúa solo en validación. */
    public static List<ModelSpec> grid(Algorithm a) {
        List<ModelSpec> out = new ArrayList<>();
        if (a == Algorithm.DIXON_COLES) return List.of(new ModelSpec(a, "", 0, 0, 0, 0));
        double[][] history = a.usesWeights()
                ? new double[][] {{7, 0}, {0, 2}, {0, 4}}
                : new double[][] {{4, 0}, {7, 0}, {0, 0}};
        for (double[] h : history) {
            if (a == Algorithm.FREQUENCY) {
                out.add(new ModelSpec(a, "", h[0], h[1], 0, 0));
                continue;
            }
            if (a == Algorithm.ELO) {
                out.add(new ModelSpec(a, "elo", h[0], h[1], 0.05, 10));
                continue;
            }
            for (String f : FEATURE_SETS) {
                double[][] hyper = switch (a) {
                    case NAIVE_BAYES -> new double[][] {{1, 0}, {20, 0}};        // alfa
                    case LOGISTIC -> new double[][] {{0.01, 5}, {0.03, 10}, {0.1, 10}, {0.1, 30}}; // tasa de aprendizaje, épocas
                    case KNN -> new double[][] {{100, 0}, {250, 0}};             // vecinos
                    case RANDOM_FOREST -> new double[][] {{4, 20}, {6, 20}};     // profundidad, peso mínimo por hoja
                    case XGBOOST -> new double[][] {{2, 80}, {2, 160}, {3, 80}}; // profundidad, árboles
                    default -> throw new IllegalStateException();
                };
                for (double[] p : hyper) out.add(new ModelSpec(a, f, h[0], h[1], p[0], p[1]));
            }
        }
        return out;
    }

    public String historyLabel() {
        return (years == 0 ? "todo el historial" : (int) years + " años")
                + (halfLife == 0 ? "" : ", peso a la mitad cada " + (int) halfLife + " años");
    }
}
