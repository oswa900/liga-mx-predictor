package mx.ligamx.predictor.picks;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.evaluation.Metrics;
import mx.ligamx.predictor.model.ScoreMatrix;

/** Reglas de las sugerencias. Los umbrales se fijan en validación y no cambian después de la prueba. */
public final class PickRules {
    public static final double MIN_PROBABILITY = 0.65;
    public static final double MIN_LIFT = 0.05;
    public static final int MIN_CASES = 50;
    public static final double MIN_WILSON = 0.60;
    public static final int MIN_TEST_CASES = 30;
    public static final double MIN_TEST_RATE = 0.60;
    public static final double MIN_VALUE = 0.05;
    static final double[] THRESHOLDS = {0.65, 0.70, 0.75, 0.80};

    public enum Status { ACTIVE, EXPERIMENTAL, DISABLED }

    /**
     * Aciertos de un tipo de sugerencia.
     *
     * @param baseRate frecuencia normal promedio de las opciones sugeridas
     */
    public record Record(int cases, int hits, double baseRate) {
        public double rate() { return cases == 0 ? 0 : (double) hits / cases; }

        /** Cuánto supera el acierto real a la frecuencia normal de lo sugerido. */
        public double realLift() { return rate() - baseRate; }

        public double wilsonLower() { return Metrics.wilsonLower(hits, cases); }
    }

    /** Regla de un tipo de sugerencia; {@code test} es null hasta ejecutar la prueba final. */
    public record FamilyRule(double threshold, Record validation, Record test, Status status) {}

    public record Candidate(Market market, double probability, double base) {
        public double lift() { return probability - base; }

        public double fairOdds() { return 1 / probability; }
    }

    private PickRules() {}

    public static Map<Market, Double> baseRates(List<Match> matches) {
        Map<Market, Double> out = new TreeMap<>();
        for (Market m : Market.values()) {
            out.put(m, matches.stream().filter(m::won).count() / (double) Math.max(1, matches.size()));
        }
        return out;
    }

    /** La mejor opción de un tipo: la que más supera su frecuencia normal. */
    public static Optional<Candidate> best(Market.Family family, ScoreMatrix matrix, Map<Market, Double> base,
                                           double threshold) {
        return Stream.of(Market.values()).filter(m -> m.family == family)
                .map(m -> new Candidate(m, m.probability(matrix), base.get(m)))
                .filter(c -> c.probability() >= Math.max(MIN_PROBABILITY, threshold) && c.lift() >= MIN_LIFT)
                .max(Comparator.comparingDouble(Candidate::lift));
    }

    public static Record evaluate(Market.Family family, List<ScoreMatrix> matrices, List<Match> matches,
                                  Map<Market, Double> base, double threshold) {
        int n = 0;
        int hits = 0;
        double baseSum = 0;
        for (int i = 0; i < matches.size(); i++) {
            Optional<Candidate> c = best(family, matrices.get(i), base, threshold);
            if (c.isPresent()) {
                n++;
                baseSum += c.get().base();
                if (c.get().market().won(matches.get(i))) hits++;
            }
        }
        return new Record(n, hits, n == 0 ? 0 : baseSum / n);
    }

    /** Elige el umbral más bajo que cumpla las reglas; si ninguno cumple, el tipo queda desactivado. */
    public static Map<Market.Family, FamilyRule> fit(List<ScoreMatrix> matrices, List<Match> matches,
                                                     Map<Market, Double> base) {
        Map<Market.Family, FamilyRule> out = new TreeMap<>();
        for (Market.Family f : Market.Family.values()) {
            Record first = null;
            for (double t : THRESHOLDS) {
                Record r = evaluate(f, matrices, matches, base, t);
                if (first == null) first = r;
                // Acertar mucho no basta si el resultado ya es frecuente: el acierto real también debe superarlo.
                if (r.cases() >= MIN_CASES && r.wilsonLower() >= MIN_WILSON && r.realLift() >= MIN_LIFT) {
                    out.put(f, new FamilyRule(t, r, null, Status.ACTIVE));
                    break;
                }
            }
            if (!out.containsKey(f)) out.put(f, new FamilyRule(MIN_PROBABILITY, first, null, Status.DISABLED));
        }
        return out;
    }

    /** Aplica el resultado de la prueba: solo puede mantener o restringir una regla, nunca relajarla. */
    public static FamilyRule afterTest(FamilyRule rule, Record test) {
        if (rule.status() == Status.DISABLED) return new FamilyRule(rule.threshold(), rule.validation(), test, Status.DISABLED);
        Status s = test.cases() < MIN_TEST_CASES ? Status.EXPERIMENTAL
                : test.rate() < MIN_TEST_RATE || test.realLift() <= 0 ? Status.DISABLED : Status.ACTIVE;
        return new FamilyRule(rule.threshold(), rule.validation(), test, s);
    }

    // ---------- Diferencia con el mercado ----------

    public static double expectedValue(double probability, double odds) { return probability * odds - 1; }

    /** Apuesta 1X2 con mayor valor esperado después del margen de seguridad. */
    public record Value(Market market, double probability, double odds, double expectedValue) {}

    public static Optional<Value> value(double[] p, Odds odds, double margin) {
        if (odds == null) return Optional.empty();
        double[] o = {odds.home(), odds.draw(), odds.away()};
        Market[] m = {Market.HOME, Market.DRAW, Market.AWAY};
        Value best = null;
        for (int c = 0; c < 3; c++) {
            double ev = expectedValue(p[c] * (1 - margin), o[c]);
            if (ev >= MIN_VALUE && (best == null || ev > best.expectedValue())) best = new Value(m[c], p[c], o[c], ev);
        }
        return Optional.ofNullable(best);
    }
}
