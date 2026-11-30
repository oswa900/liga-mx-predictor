package mx.ligamx.predictor.app;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.evaluation.Selection;
import mx.ligamx.predictor.features.FeatureBuilder;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.model.Blending;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.ScoreMatrix;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickRules;

/** Predicciones para la consola y la web. Es la única clase que combina modelos, cuotas y sugerencias. */
public class PredictionService {
    /** Datos mínimos de cada equipo para sugerir algo. */
    static final int MIN_RECENT_GAMES = 10;
    static final int RECENT_DAYS = 365;

    public record Score(int home, int away, double probability) {}

    public record MarketRow(Market market, String label, String family, double probability, double baseRate,
                            double fairOdds) {}

    public record Suggestion(Market market, String label, String family, double probability, double baseRate,
                             double fairOdds, int historyCases, double historyRate, double historyBase,
                             boolean advantageProven) {}

    public record ValueRow(Market market, String label, double probability, double averageOdds, double expectedValue,
                           boolean proven) {}

    /**
     * @param main          1X2 del modelo sin cuotas (base de las sugerencias y del valor)
     * @param shown         1X2 que se muestra; incluye las cuotas si son recientes
     * @param scores        marcadores más probables
     * @param grid          probabilidad de cada marcador de 0-0 a 5-5
     * @param blockers      motivos por los que no puede haber sugerencias
     */
    public record Result(String home, String away, LocalDate date, Stage stage, int leg, Integer aggregateLead,
                         double[] main, double[] shown, boolean usesOdds, Map<String, double[]> models,
                         double expectedHome, double expectedAway, List<Score> scores, double[][] grid,
                         List<MarketRow> markets, Suggestion suggestion, List<Suggestion> otherSuggestions,
                         ValueRow value, Map<String, Double> features, List<String> blockers, List<String> warnings,
                         String modelVersion, LocalDate dataEnd) {}

    private final List<Match> matches;
    private final ModelStore.Bundle bundle;
    private final TeamResolver teams;
    private final Map<LocalDate, FeatureBuilder.Prepared> cache = new HashMap<>();

    public PredictionService(List<Match> matches, ModelStore.Bundle bundle, TeamResolver teams) {
        this.matches = matches;
        this.bundle = bundle;
        this.teams = teams;
    }

    public ModelStore.Meta meta() { return bundle.meta(); }

    public LocalDate dataEnd() {
        return matches.stream().map(Match::date).max(LocalDate::compareTo).orElseThrow();
    }

    /**
     * @param odds     cuotas 1X2; null si no hay
     * @param fresh    true si las cuotas tienen 2 horas o menos
     * @param external motivos adicionales para no sugerir (horario sin confirmar, resultados pendientes...)
     */
    public synchronized Result predict(MatchContext c, Odds odds, boolean fresh, List<String> external) {
        if (!teams.exists(c.home()) || !teams.exists(c.away())) throw new IllegalArgumentException("Equipo desconocido");
        if (c.home().equals(c.away())) throw new IllegalArgumentException("Elige dos equipos distintos");
        if (!c.date().isAfter(dataEnd())) {
            throw new IllegalArgumentException("La fecha debe ser posterior al " + dataEnd()
                    + ", porque el modelo ya conoce esos resultados");
        }
        Selection sel = bundle.meta().selection();
        FeatureBuilder.Prepared prepared = cache.computeIfAbsent(c.date(),
                d -> new FeatureBuilder(sel.dixonColes()).prepare(matches, d));
        FeatureBuilder.Snapshot snap = prepared.snapshot(c);
        if (!List.copyOf(snap.features().keySet()).equals(bundle.meta().featureNames())) {
            throw new IllegalStateException("Las variables no coinciden con las del modelo. Ejecuta train");
        }
        Row row = new Row(null, snap.features(), snap.matrix());

        List<double[]> raw = new ArrayList<>();
        Map<String, double[]> all = new LinkedHashMap<>();
        for (ModelSpec s : sel.members()) {
            double[] p = bundle.models().get(s.algorithm()).predict(row);
            raw.add(p);
            all.put(s.algorithm().name(), Blending.temper(p, sel.temperatures().get(s.algorithm().name())));
        }
        all.put(Selection.ENSEMBLE, Blending.temper(Blending.pool(sel.weights(), raw),
                sel.temperatures().get(Selection.ENSEMBLE)));
        double[] main = all.get(sel.chosen());
        boolean usesOdds = sel.useMarket() && odds != null && fresh;
        double[] shown = usesOdds ? Blending.market(main, odds.fairProbabilities(), sel.marketCoef()) : main;
        ScoreMatrix mainMatrix = snap.matrix().withOutcome(main);
        ScoreMatrix matrix = snap.matrix().withOutcome(shown);

        List<String> blockers = new ArrayList<>(external);
        for (String t : List.of(c.home(), c.away())) {
            if (snap.state().gamesSince(t, c.date().minusDays(RECENT_DAYS)) < MIN_RECENT_GAMES) {
                blockers.add("Hay pocos partidos recientes de " + teams.team(t).name());
            }
        }
        Integer lead = snap.state().aggregateLead(c);
        if (c.stage() == Stage.UNKNOWN) blockers.add("La fase del partido no está confirmada");
        else if (c.stage().twoLegged() && c.leg() == 0) blockers.add("No se sabe si es ida o vuelta");
        else if (c.leg() == 2 && lead == null) blockers.add("Falta el marcador de la ida");

        List<String> warnings = new ArrayList<>();
        if (!bundle.meta().beatsFrequency()) {
            warnings.add("En la prueba final, el modelo no superó a la frecuencia histórica");
        } else if (!bundle.meta().advantageProven()) {
            warnings.add("En la prueba final, la ventaja del modelo sobre la frecuencia histórica no quedó demostrada");
        }
        if (bundle.meta().marketBetter()) {
            warnings.add("En la prueba final, las cuotas del mercado predijeron mejor que este modelo");
        }
        if (odds != null && !fresh) warnings.add("Las cuotas tienen más de 2 horas y no se usan");

        List<Suggestion> suggestions = suggestions(mainMatrix, blockers);
        ValueRow value = null;
        if (blockers.isEmpty() && odds != null && fresh) {
            value = PickRules.value(main, odds, sel.valueMargin())
                    .map(v -> new ValueRow(v.market(), v.market().label, v.probability(), v.odds(), v.expectedValue(),
                            bundle.meta().valueProven())).orElse(null);
        }
        List<MarketRow> markets = new ArrayList<>();
        for (Market m : Market.values()) {
            double p = m.probability(matrix);
            markets.add(new MarketRow(m, m.label, m.family.label, p, sel.baseRates().get(m), 1 / p));
        }
        return new Result(c.home(), c.away(), c.date(), c.stage(), c.leg(), lead, main, shown, usesOdds, all,
                matrix.expectedHome(), matrix.expectedAway(), top(matrix), grid(matrix), markets,
                suggestions.isEmpty() ? null : suggestions.get(0),
                suggestions.size() < 2 ? List.of() : suggestions.subList(1, suggestions.size()), value,
                finite(snap.features()), blockers, warnings, bundle.meta().version(), dataEnd());
    }

    /**
     * Como máximo, una opción por tipo, y solo de tipos activos. Va primero la que más supera
     * su frecuencia normal; esa es la única sugerencia principal.
     */
    private List<Suggestion> suggestions(ScoreMatrix matrix, List<String> blockers) {
        if (!blockers.isEmpty()) return List.of();
        List<Suggestion> active = new ArrayList<>();
        bundle.meta().rules().forEach((family, rule) -> {
            if (rule.status() != PickRules.Status.ACTIVE) return;
            PickRules.best(family, matrix, bundle.meta().selection().baseRates(), rule.threshold()).ifPresent(x -> {
                // Se muestra el historial de la prueba, que no se usó para elegir las reglas.
                PickRules.Record r = rule.test() != null ? rule.test() : rule.validation();
                active.add(new Suggestion(x.market(), x.market().label, family.label, x.probability(), x.base(),
                        x.fairOdds(), r.cases(), r.rate(), r.baseRate(),
                        rule.test() != null && r.wilsonLower() > r.baseRate()));
            });
        });
        active.sort(Comparator.comparingDouble((Suggestion s) -> s.probability() - s.baseRate()).reversed());
        return active;
    }

    private static List<Score> top(ScoreMatrix m) {
        List<Score> all = new ArrayList<>();
        for (int h = 0; h < ScoreMatrix.MAX; h++) {
            for (int a = 0; a < ScoreMatrix.MAX; a++) all.add(new Score(h, a, m.get(h, a)));
        }
        all.sort(Comparator.comparingDouble(Score::probability).reversed());
        return List.copyOf(all.subList(0, 6));
    }

    private static double[][] grid(ScoreMatrix m) {
        double[][] g = new double[6][6];
        for (int h = 0; h < 6; h++) for (int a = 0; a < 6; a++) g[h][a] = m.get(h, a);
        return g;
    }

    /** JSON no admite NaN: los datos faltantes se envían como null. */
    private static Map<String, Double> finite(Map<String, Double> f) {
        Map<String, Double> out = new LinkedHashMap<>();
        f.forEach((k, v) -> out.put(k, Double.isFinite(v) ? v : null));
        return out;
    }
}
