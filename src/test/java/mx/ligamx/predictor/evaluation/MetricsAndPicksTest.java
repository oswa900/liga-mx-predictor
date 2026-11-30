package mx.ligamx.predictor.evaluation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.features.Preprocessor;
import mx.ligamx.predictor.model.Blending;
import mx.ligamx.predictor.model.ModelFactory;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.ModelSpec.Algorithm;
import mx.ligamx.predictor.model.OutcomeModel;
import mx.ligamx.predictor.model.ScoreMatrix;
import mx.ligamx.predictor.model.TribuoModel;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MetricsAndPicksTest {
    @Test
    void metricsMatchHandCalculatedValues() {
        double[] p = {0.5, 0.3, 0.2};
        assertEquals(0.693147, Metrics.logLoss(p, 0), 1e-6);
        // local: ((0.5-1)² + (0.8-1)²) / 2
        assertEquals(0.145, Metrics.rps(p, 0), 1e-12);
        // visitante: (0.5² + 0.8²) / 2
        assertEquals(0.445, Metrics.rps(p, 2), 1e-12);
        assertEquals(0.25 + 0.09 + 0.04, Metrics.brier(p, 0), 1e-12);
        assertEquals(0.4920, Metrics.wilsonLower(59, 100), 1e-4);
        var r = Metrics.report(new double[][] {p, p}, new int[] {0, 2});
        assertEquals(0.5, r.accuracy());
        assertEquals((2.0 / 3) / 3, r.macroF1(), 1e-12);
    }

    @Test
    void weightsAndTemperatureAreValid() {
        Random rnd = new Random(1);
        int n = 6000; // con pocas filas, el peso depende demasiado del azar
        int[] y = new int[n];
        double[][] good = new double[n][];
        double[][] bad = new double[n][];
        for (int i = 0; i < n; i++) {
            double h = 0.2 + 0.5 * rnd.nextDouble();
            double[] truth = {h, 0.2, 0.8 - h};
            double u = rnd.nextDouble();
            y[i] = u < truth[0] ? 0 : u < truth[0] + truth[1] ? 1 : 2;
            good[i] = truth;
            bad[i] = new double[] {truth[2], truth[1], truth[0]};
        }
        double[] w = Blending.fitWeights(List.of(good, bad), y);
        assertEquals(1, w[0] + w[1], 1e-9);
        assertTrue(w[0] > 0.85 && w[1] >= 0);
        double[][] overconfident = new double[n][];
        for (int i = 0; i < n; i++) overconfident[i] = Blending.temper(good[i], 0.5);
        assertEquals(2, Blending.fitTemperature(overconfident, y), 0.5);
        double[] coef = Blending.fitMarket(bad, good, y);
        assertTrue(coef[1] > 0.6 && coef[0] < 0.3);
    }

    @Test
    void likelyButUnderpricedFavouriteIsNotValue() {
        assertEquals(-0.0625, PickRules.expectedValue(0.75, 1.25), 1e-12);
        assertTrue(PickRules.value(new double[] {0.75, 0.15, 0.10}, new Odds(1.25, 5, 9), 0).isEmpty());
        var v = PickRules.value(new double[] {0.5, 0.25, 0.25}, new Odds(2.4, 3, 3), 0).orElseThrow();
        assertEquals(Market.HOME, v.market());
        assertEquals(0.2, v.expectedValue(), 1e-12);
        assertTrue(PickRules.value(new double[] {0.5, 0.25, 0.25}, new Odds(2.2, 3, 3), 0.1).isEmpty());
        assertTrue(PickRules.value(new double[] {0.9, 0.05, 0.05}, null, 0).isEmpty());
    }

    @Test
    void commonOutcomeWithoutLiftIsNotSuggested() {
        ScoreMatrix m = ScoreMatrix.dixonColes(1.5, 1.2, 0);
        Map<Market, Double> base = new TreeMap<>();
        for (Market k : Market.values()) base.put(k, k.probability(m) - 0.01);
        for (Market.Family f : Market.Family.values()) {
            assertTrue(PickRules.best(f, m, base, 0.65).isEmpty(), "puede no haber ninguna sugerencia");
        }
        base.put(Market.OVER_1_5, Market.OVER_1_5.probability(m) - 0.06);
        assertEquals(Market.OVER_1_5, PickRules.best(Market.Family.GOALS, m, base, 0.65).orElseThrow().market());
    }

    @Test
    void testCanOnlyRestrictRules() {
        var ok = new PickRules.Record(60, 45, 0.5);
        var active = new PickRules.FamilyRule(0.7, ok, null, PickRules.Status.ACTIVE);
        assertEquals(PickRules.Status.ACTIVE, PickRules.afterTest(active, new PickRules.Record(30, 18, 0.5)).status());
        assertEquals(PickRules.Status.DISABLED, PickRules.afterTest(active, new PickRules.Record(30, 17, 0.5)).status());
        assertEquals(PickRules.Status.EXPERIMENTAL, PickRules.afterTest(active, new PickRules.Record(29, 29, 0.5)).status());
        assertEquals(PickRules.Status.DISABLED, PickRules.afterTest(active, new PickRules.Record(40, 30, 0.76)).status(),
                "75% de acierto no sirve si lo normal es 76%");
        var off = new PickRules.FamilyRule(0.7, ok, null, PickRules.Status.DISABLED);
        assertEquals(PickRules.Status.DISABLED, PickRules.afterTest(off, new PickRules.Record(100, 100, 0.5)).status());
    }

    @Test
    void highHitRateWithoutRealLiftIsDisabled() {
        // El modelo siempre predice más goles de lo normal, pero los resultados no cambian.
        ScoreMatrix optimistic = ScoreMatrix.dixonColes(2.2, 1.6, 0);
        List<Match> played = new ArrayList<>();
        List<ScoreMatrix> matrices = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            played.add(new Match("2025-A", LocalDate.of(2025, 8, 1).plusDays(i), null, "a", "b", i % 4 == 0 ? 0 : 2, 1,
                    Stage.REGULAR, 1, 0, Match.Confidence.CONFIRMED, "A+B", "", null, null, null, null));
            matrices.add(optimistic);
        }
        Map<Market, Double> base = PickRules.baseRates(played);
        assertEquals(0.75, base.get(Market.OVER_1_5), 1e-9);
        var rule = PickRules.fit(matrices, played, base).get(Market.Family.GOALS);
        assertEquals(200, rule.validation().cases());
        assertEquals(0.75, rule.validation().rate(), 1e-9);
        assertEquals(PickRules.Status.DISABLED, rule.status());
    }

    @Test
    void marketsSettleOn90MinuteScore() {
        assertTrue(Market.DRAW.won(2, 2) && Market.HOME_OR_DRAW.won(2, 2) && !Market.HOME_OR_AWAY.won(2, 2));
        assertTrue(Market.OVER_2_5.won(2, 1) && Market.UNDER_3_5.won(2, 1) && Market.BTTS_YES.won(2, 1));
        assertTrue(Market.BTTS_NO.won(3, 0) && Market.AWAY.won(0, 1) && Market.DRAW_OR_AWAY.won(0, 1));
    }

    @Test
    void preprocessorUsesOnlyTrainingRows() {
        List<Map<String, Double>> train = List.of(Map.of("x", 1.0), Map.of("x", 3.0), Map.of("x", Double.NaN));
        var pre = Preprocessor.fit(train, List.of("x"), false);
        var before = pre.transform(Map.of("x", 1000.0));
        assertEquals(1.0, pre.transform(Map.of("x", Double.NaN)).get("x#missing"));
        assertEquals(before, pre.transform(Map.of("x", 1000.0)), "transformar no cambia los parámetros");
        var bins = Preprocessor.fit(train, List.of("x"), true);
        assertTrue(bins.transform(Map.of("x", Double.NaN)).containsKey("x#missing"));
        assertTrue(bins.transform(Map.of("x", -5.0)).values().stream().allMatch(v -> v >= 0));
    }

    private static List<Row> rows(int n) {
        Random rnd = new Random(5);
        List<Row> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            double x = rnd.nextGaussian();
            int hg = rnd.nextDouble() < 0.5 + 0.3 * Math.tanh(x) ? 2 : rnd.nextInt(2);
            Map<String, Double> f = new HashMap<>();
            f.put("elo_diff", 100 * x);
            f.put("elo_home", 1500 + 50 * x);
            f.put("form_a", rnd.nextInt(10) == 0 ? Double.NaN : rnd.nextGaussian());
            f.put("extra_b", rnd.nextGaussian());
            Match m = new Match("2020-A", LocalDate.of(2020, 1, 1).plusDays(i), null, "a", "b", hg, 1, Stage.REGULAR,
                    1, 0, Match.Confidence.CONFIRMED, "A+B", "", null, null, null, null);
            out.add(new Row(m, f, ScoreMatrix.dixonColes(1.5, 1.1, 0)));
        }
        return out;
    }

    @Test
    void everyModelIsValidReproducibleAndSurvivesSaveAndLoad(@TempDir java.nio.file.Path dir) throws Exception {
        List<Row> rows = rows(600);
        LocalDate asOf = rows.get(500).match().date();
        for (Algorithm a : Algorithm.values()) {
            List<ModelSpec> grid = ModelSpec.grid(a);
            ModelSpec spec = grid.get(grid.size() - 1);
            OutcomeModel m1 = ModelFactory.train(spec, rows, asOf);
            OutcomeModel m2 = ModelFactory.train(spec, rows, asOf);
            for (Row r : rows.subList(500, 520)) {
                double[] p = m1.predict(r);
                assertEquals(1, p[0] + p[1] + p[2], 1e-6, a.name());
                assertTrue(p[0] > 0 && p[1] > 0 && p[2] > 0, a.name());
                assertArrayEquals(p, m2.predict(r), 1e-9, a.name());
            }
            if (m1 instanceof TribuoModel t) {
                t.save(dir, a.name());
                TribuoModel loaded = TribuoModel.load(dir, a.name());
                for (Row r : rows.subList(500, 520)) assertArrayEquals(t.predict(r), loaded.predict(r), 1e-9, a.name());
            }
        }
    }

    @Test
    void trainingIgnoresRowsOnOrAfterTheCutoff() {
        List<Row> rows = rows(600);
        LocalDate asOf = rows.get(400).match().date();
        List<Row> corrupted = new ArrayList<>(rows.subList(0, 400));
        List<Row> future = new ArrayList<>(rows.subList(400, 600));
        Collections.reverse(future);
        for (Row r : future) {
            Map<String, Double> f = new HashMap<>(r.features());
            f.replaceAll((k, v) -> 1e6);
            corrupted.add(new Row(r.match(), f, r.matrix()));
        }
        ModelSpec spec = ModelSpec.grid(Algorithm.LOGISTIC).get(0);
        assertArrayEquals(ModelFactory.train(spec, rows, asOf).predict(rows.get(450)),
                ModelFactory.train(spec, corrupted, asOf).predict(rows.get(450)), 0);
    }
}
