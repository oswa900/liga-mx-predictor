package mx.ligamx.predictor.clean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.domain.Match;

/** Decide si los datos tienen calidad suficiente para entrenar. */
public final class QualityGate {
    public static final double MIN_TOTAL = 0.95;
    public static final double MIN_TOURNAMENT = 0.90;

    /** Cobertura respecto a A. */
    public record Coverage(int inA, int accepted) {
        public double rate() { return inA == 0 ? 1 : (double) accepted / inA; }
    }

    public record Report(boolean passed, int totalA, int acceptedA, int rejectedA, int unreadableA,
                         Map<String, Coverage> byTournament, Map<String, Integer> byConfidence,
                         Map<String, Integer> bySources, Map<String, Integer> byReason,
                         int conflicts, Map<String, Integer> unknownTeams, List<String> problems) {}

    private QualityGate() {}

    /**
     * @param aByTournament filas legibles de A por torneo
     * @param unreadable    filas de A que no se pudieron leer
     */
    public static Report check(Map<String, Integer> aByTournament, int unreadable, MatchReconciler.Result r,
                               Map<String, Integer> acceptedInA, Map<String, Integer> unknownTeams) {
        Map<String, Integer> byConfidence = new TreeMap<>();
        Map<String, Integer> bySources = new TreeMap<>();
        Map<String, Integer> byReason = new TreeMap<>();
        for (Match m : r.accepted()) {
            byConfidence.merge(m.confidence().name(), 1, Integer::sum);
            bySources.merge(m.sources(), 1, Integer::sum);
        }
        int rejectedA = 0;
        for (var x : r.rejected()) {
            byReason.merge((x.inA() ? "" : "(fuera de A) ") + x.reason(), 1, Integer::sum);
            if (x.inA()) rejectedA++;
        }
        List<String> problems = new ArrayList<>();
        Map<String, Coverage> cov = new TreeMap<>();
        int readable = 0;
        int accepted = 0;
        for (var e : aByTournament.entrySet()) {
            Coverage c = new Coverage(e.getValue(), acceptedInA.getOrDefault(e.getKey(), 0));
            cov.put(e.getKey(), c);
            readable += c.inA();
            accepted += c.accepted();
            if (c.rate() < MIN_TOURNAMENT) {
                problems.add(String.format("%s: solo se aceptó %.1f%%", e.getKey(), 100 * c.rate()));
            }
        }
        int total = readable + unreadable;
        if (total == 0) problems.add("No hay datos de football-data");
        else if ((double) accepted / total < MIN_TOTAL) {
            problems.add(String.format("En total solo se aceptó %.1f%%", 100.0 * accepted / total));
        }
        if (accepted + rejectedA + unreadable != total) {
            problems.add("Los totales de A no cuadran: " + accepted + " + " + rejectedA + " + " + unreadable
                    + " ≠ " + total);
        }
        if (!unknownTeams.isEmpty()) problems.add("Equipos sin relacionar: " + unknownTeams);
        return new Report(problems.isEmpty(), total, accepted, rejectedA, unreadable, cov, byConfidence, bySources,
                byReason, r.conflicts().size(), unknownTeams, problems);
    }
}
