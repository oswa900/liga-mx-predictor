package mx.ligamx.predictor.evaluation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.features.FeatureBuilder;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.model.Blending;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.ScoreMatrix;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickRules;

/** Aplica la configuración fijada, sin ajustar nada, a torneos que no se usaron para elegirla. */
public final class FinalTest {
    /** Diferencia de log loss (modelo − referencia). Si todo el intervalo es negativo, el modelo es mejor. */
    public record Comparison(String reference, int n, BlockBootstrap.Interval difference) {}

    public record Goals(double scoreLogLossRaw, double scoreLogLossAdjusted, double maeHome, double maeAway,
                        Map<String, double[]> brierRawAdjustedBase) {}

    public record Group(int n, double logLoss, double accuracy) {}

    /** Predicción guardada antes de conocer el resultado, dentro de la simulación cronológica. */
    public record Prediction(String tournament, LocalDate date, String home, String away, int homeGoals,
                             int awayGoals, double[] probabilities, double expectedHome, double expectedAway) {}

    public record Result(Instant runAt, String dataSha256, List<String> tournaments, int n, String chosen,
                         Map<String, Metrics.Report> models, double alwaysHomeAccuracy,
                         Metrics.Report market, Metrics.Report chosenOnMarketMatches, Metrics.Report withOdds,
                         List<Comparison> comparisons, boolean beatsFrequency, Map<String, Group> byTournament,
                         Map<String, Group> byStage, int singleSource, Group withoutSingleSource, Goals goals,
                         Map<Market.Family, PickRules.FamilyRule> rules, ValueSimulation value,
                         boolean valueProven, List<Prediction> predictions) {}

    private FinalTest() {}

    public static Result run(Selection s, List<Match> matches, List<String> tournaments, String dataSha) {
        List<Row> rows = new FeatureBuilder(s.dixonColes()).build(matches, Validator.FEATURES_FROM);
        List<Row> test = WalkForwardEvaluator.rowsOf(rows, tournaments);
        int[] y = WalkForwardEvaluator.outcomes(test);

        List<double[][]> members = s.members().parallelStream()
                .map(m -> WalkForwardEvaluator.predict(m, rows, tournaments)).toList();
        Map<String, double[][]> predictions = new LinkedHashMap<>();
        for (int m = 0; m < members.size(); m++) {
            String name = s.members().get(m).algorithm().name();
            predictions.put(name, temper(members.get(m), s.temperatures().get(name)));
        }
        predictions.put(Selection.ENSEMBLE,
                temper(Validator.pool(members, s.weights()), s.temperatures().get(Selection.ENSEMBLE)));
        double[][] chosen = predictions.get(s.chosen());
        Map<String, Metrics.Report> reports = new LinkedHashMap<>();
        predictions.forEach((k, p) -> reports.put(k, Metrics.report(p, y)));

        // Referencias y versión con cuotas, siempre sobre los mismos partidos.
        int[] idx = IntStream.range(0, y.length).filter(i -> test.get(i).match().odds() != null).toArray();
        List<Row> oddsRows = IntStream.of(idx).mapToObj(test::get).toList();
        int[] oy = Validator.pick(y, idx);
        double[][] chosenOdds = Validator.pick(chosen, idx);
        double[][] market = oddsRows.stream().map(r -> r.match().odds().fairProbabilities()).toArray(double[][]::new);
        double[][] blended = new double[oy.length][];
        for (int i = 0; i < oy.length; i++) blended[i] = Blending.market(chosenOdds[i], market[i], s.marketCoef());

        List<LocalDate> dates = test.stream().map(r -> r.match().date()).toList();
        List<LocalDate> oddsDates = oddsRows.stream().map(r -> r.match().date()).toList();
        List<Comparison> comparisons = new ArrayList<>();
        Comparison frequency = compare("Frecuencia histórica", chosen,
                predictions.get(ModelSpec.Algorithm.FREQUENCY.name()), y, dates);
        comparisons.add(frequency);
        comparisons.add(compare("Elo", chosen, predictions.get(ModelSpec.Algorithm.ELO.name()), y, dates));
        comparisons.add(compare("Ensamble", chosen, predictions.get(Selection.ENSEMBLE), y, dates));
        comparisons.add(compare("Mercado (modelo sin cuotas)", chosenOdds, market, oy, oddsDates));
        comparisons.add(compare("Mercado (versión con cuotas)", blended, market, oy, oddsDates));

        List<ScoreMatrix> adjusted = new ArrayList<>();
        for (int i = 0; i < test.size(); i++) adjusted.add(test.get(i).matrix().withOutcome(chosen[i]));
        List<Match> played = test.stream().map(Row::match).toList();

        Map<Market.Family, PickRules.FamilyRule> rules = new TreeMap<>();
        s.rules().forEach((f, r) -> rules.put(f, PickRules.afterTest(r,
                PickRules.evaluate(f, adjusted, played, s.baseRates(), r.threshold()))));
        ValueSimulation value = ValueSimulation.run(oddsRows, chosenOdds, s.valueMargin());
        boolean proven = value.bets() >= PickRules.MIN_TEST_CASES && value.roi().low() > 0;

        int[] confirmed = IntStream.range(0, y.length)
                .filter(i -> played.get(i).confidence() == Match.Confidence.CONFIRMED).toArray();
        List<Prediction> saved = new ArrayList<>();
        for (int i = 0; i < played.size(); i++) {
            Match m = played.get(i);
            saved.add(new Prediction(m.tournament(), m.date(), m.home(), m.away(), m.homeGoals(), m.awayGoals(),
                    chosen[i], adjusted.get(i).expectedHome(), adjusted.get(i).expectedAway()));
        }
        double alwaysHome = IntStream.of(y).filter(v -> v == 0).count() / (double) y.length;
        return new Result(Instant.now(), dataSha, tournaments, y.length, s.chosen(), reports, alwaysHome,
                Metrics.report(market, oy), Metrics.report(chosenOdds, oy), Metrics.report(blended, oy), comparisons,
                frequency.difference().mean() < 0, groups(played, chosen, y, Match::tournament),
                groups(played, chosen, y, m -> m.stage().name()), y.length - confirmed.length,
                group(chosen, y, confirmed), goals(test, adjusted, s.baseRates()), rules, value, proven, saved);
    }

    private static double[][] temper(double[][] p, double t) {
        double[][] out = new double[p.length][];
        for (int i = 0; i < p.length; i++) out[i] = Blending.temper(p[i], t);
        return out;
    }

    private static Comparison compare(String name, double[][] model, double[][] ref, int[] y, List<LocalDate> dates) {
        double[] d = new double[y.length];
        for (int i = 0; i < y.length; i++) d[i] = Metrics.logLoss(model[i], y[i]) - Metrics.logLoss(ref[i], y[i]);
        return new Comparison(name, y.length, BlockBootstrap.mean(d, dates, Validator.seed()));
    }

    private static Map<String, Group> groups(List<Match> m, double[][] p, int[] y, Function<Match, String> key) {
        Map<String, Group> out = new TreeMap<>();
        for (String k : m.stream().map(key).distinct().toList()) {
            out.put(k, group(p, y, IntStream.range(0, y.length).filter(i -> key.apply(m.get(i)).equals(k)).toArray()));
        }
        return out;
    }

    private static Group group(double[][] p, int[] y, int[] idx) {
        if (idx.length == 0) return new Group(0, Double.NaN, Double.NaN);
        Metrics.Report r = Metrics.report(Validator.pick(p, idx), Validator.pick(y, idx));
        return new Group(r.n(), r.logLoss(), r.accuracy());
    }

    private static Goals goals(List<Row> rows, List<ScoreMatrix> adjusted, Map<Market, Double> base) {
        int n = rows.size();
        double raw = 0;
        double adj = 0;
        double maeH = 0;
        double maeA = 0;
        for (int i = 0; i < n; i++) {
            Match m = rows.get(i).match();
            raw -= Math.log(Math.max(1e-12, rows.get(i).matrix().get(m.homeGoals(), m.awayGoals())));
            adj -= Math.log(Math.max(1e-12, adjusted.get(i).get(m.homeGoals(), m.awayGoals())));
            maeH += Math.abs(adjusted.get(i).expectedHome() - m.homeGoals());
            maeA += Math.abs(adjusted.get(i).expectedAway() - m.awayGoals());
        }
        Map<String, double[]> brier = new LinkedHashMap<>();
        for (Market k : List.of(Market.OVER_1_5, Market.OVER_2_5, Market.OVER_3_5, Market.BTTS_YES)) {
            brier.put(k.label, new double[] {
                brier(rows, k, i -> k.probability(rows.get(i).matrix())),
                brier(rows, k, i -> k.probability(adjusted.get(i))),
                brier(rows, k, i -> base.get(k))});
        }
        return new Goals(raw / n, adj / n, maeH / n, maeA / n, brier);
    }

    private static double brier(List<Row> rows, Market k, ToDoubleFunction<Integer> p) {
        return IntStream.range(0, rows.size())
                .mapToDouble(i -> Math.pow(p.applyAsDouble(i) - (k.won(rows.get(i).match()) ? 1 : 0), 2))
                .average().orElse(Double.NaN);
    }
}
