package mx.ligamx.predictor.evaluation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.features.FeatureBuilder;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.model.Blending;
import mx.ligamx.predictor.model.DixonColesModel;
import mx.ligamx.predictor.model.ModelFactory;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.ModelSpec.Algorithm;
import mx.ligamx.predictor.model.ScoreMatrix;
import mx.ligamx.predictor.picks.PickRules;

/**
 * Elige toda la configuración usando solo los torneos de validación. Recibe únicamente partidos anteriores a la
 * prueba, por lo que no puede consultarla ni por error.
 */
public class Validator {
    public static final List<String> VALIDATION = List.of("2024-A", "2025-C", "2025-A");
    public static final List<String> TEST = List.of("2026-C", "2026-A");
    /** Inicio de los datos con dos fuentes; lo anterior solo inicializa. */
    public static final LocalDate FEATURES_FROM = LocalDate.of(2012, 7, 1);
    /** Diferencia de log loss que se considera un empate. */
    static final double TIE = 0.002;

    public record GridResult(ModelSpec spec, double logLoss) {}

    /**
     * @param grid       todas las configuraciones probadas
     * @param candidates métricas por candidato, con calibración ajustada en los otros torneos
     * @param validationTournaments log loss del modelo elegido por torneo
     */
    public record Output(Selection selection, List<GridResult> grid, Map<String, Double> dixonColesGrid,
                         Map<String, Metrics.Report> candidates, Double marketLogLoss, Double modelLogLossWithOdds,
                         Double blendedLogLoss, Map<String, BlockBootstrap.Interval> valueRoi,
                         Map<String, Double> validationTournaments) {}

    private final Consumer<String> log;

    public Validator(Consumer<String> log) { this.log = log; }

    public Output run(List<Match> matches, String dataSha) {
        LocalDate testStart = matches.stream().filter(m -> TEST.contains(m.tournament())).map(Match::date)
                .min(LocalDate::compareTo).orElse(LocalDate.MAX);
        List<Match> visible = matches.stream()
                .filter(m -> !TEST.contains(m.tournament()) && m.date().isBefore(testStart)).toList();

        // 1. Dixon-Coles
        LocalDate valStart = visible.stream().filter(m -> VALIDATION.contains(m.tournament())).map(Match::date)
                .min(LocalDate::compareTo).orElseThrow();
        Map<String, Double> dcGrid = new LinkedHashMap<>();
        DixonColesModel.Config bestDc = null;
        double bestDcLoss = Double.MAX_VALUE;
        for (double hl : new double[] {120, 180, 250, 400, 700}) {
            for (double sd : new double[] {0.15, 0.25, 0.35, 0.50}) {
                var cfg = new DixonColesModel.Config(hl, sd, DixonColesModel.Config.DEFAULT.homeSd());
                List<Row> r = WalkForwardEvaluator.rowsOf(new FeatureBuilder(cfg).build(visible, valStart), VALIDATION);
                double[][] p = r.stream().map(x -> x.matrix().outcome()).toArray(double[][]::new);
                double ll = Metrics.meanLogLoss(p, WalkForwardEvaluator.outcomes(r));
                dcGrid.put("vida media " + (int) hl + " días, sd " + sd, ll);
                if (ll < bestDcLoss) {
                    bestDcLoss = ll;
                    bestDc = cfg;
                }
            }
        }
        log.accept(String.format("Dixon-Coles: %s, log loss %.4f", bestDc, bestDcLoss));

        // 2. Variables y búsqueda por algoritmo
        List<Row> rows = new FeatureBuilder(bestDc).build(visible, FEATURES_FROM);
        List<Row> val = WalkForwardEvaluator.rowsOf(rows, VALIDATION);
        int[] y = WalkForwardEvaluator.outcomes(val);
        log.accept("Filas con variables: " + rows.size() + "; validación: " + val.size());

        List<GridResult> grid = new ArrayList<>();
        List<ModelSpec> members = new ArrayList<>();
        List<double[][]> predictions = new ArrayList<>();
        for (Algorithm a : Algorithm.values()) {
            List<GridResult> tried = ModelSpec.grid(a).parallelStream()
                    .map(s -> new GridResult(s, Metrics.meanLogLoss(
                            WalkForwardEvaluator.predict(s, rows, VALIDATION), y))).toList();
            // Con empate exacto gana la primera opción de la lista (orden estable).
            GridResult best = tried.stream().min(Comparator.comparingDouble(GridResult::logLoss)).orElseThrow();
            grid.addAll(tried);
            members.add(best.spec());
            predictions.add(WalkForwardEvaluator.predict(best.spec(), rows, VALIDATION));
            log.accept(String.format("%-22s %.4f  (%d configuraciones; %s; %s)", a.label, best.logLoss(), tried.size(),
                    best.spec().historyLabel(), best.spec().features()));
        }

        // 3. Candidatos: la calibración y los pesos se ajustan sin el torneo que se evalúa.
        Map<String, double[][]> crossFitted = new LinkedHashMap<>();
        Map<String, Double> temperatures = new LinkedHashMap<>();
        for (int m = 0; m < members.size(); m++) {
            String name = members.get(m).algorithm().name();
            crossFitted.put(name, crossFit(Collections.singletonList(predictions.get(m)), val, y));
            temperatures.put(name, Blending.fitTemperature(predictions.get(m), y));
        }
        crossFitted.put(Selection.ENSEMBLE, crossFit(predictions, val, y));
        double[] weights = Blending.fitWeights(predictions, y);
        temperatures.put(Selection.ENSEMBLE, Blending.fitTemperature(pool(predictions, weights), y));

        Map<String, Metrics.Report> reports = new LinkedHashMap<>();
        crossFitted.forEach((k, p) -> reports.put(k, Metrics.report(p, y)));
        double bestLoss = reports.values().stream().mapToDouble(Metrics.Report::logLoss).min().orElseThrow();
        // Los candidatos están ordenados del más simple al más complejo.
        String chosen = reports.entrySet().stream().filter(e -> e.getValue().logLoss() <= bestLoss + TIE)
                .map(Map.Entry::getKey).findFirst().orElseThrow();
        double[][] final1x2 = crossFitted.get(chosen);
        log.accept("Modelo elegido: " + chosen);

        // 4. Versión con cuotas, solo en partidos que las tienen
        int[] withOdds = IntStream.range(0, val.size()).filter(i -> val.get(i).match().odds() != null).toArray();
        List<Row> oddsRows = IntStream.of(withOdds).mapToObj(val::get).toList();
        int[] oy = WalkForwardEvaluator.outcomes(oddsRows);
        double[][] market = oddsRows.stream().map(r -> r.match().odds().fairProbabilities()).toArray(double[][]::new);
        double[][] modelOdds = IntStream.of(withOdds).mapToObj(i -> final1x2[i]).toArray(double[][]::new);
        double[][] blended = new double[oy.length][];
        for (String t : VALIDATION) {
            int[] in = IntStream.range(0, oy.length).filter(i -> !tournament(oddsRows, i).equals(t)).toArray();
            double[] coef = Blending.fitMarket(pick(modelOdds, in), pick(market, in), pick(oy, in));
            for (int i = 0; i < oy.length; i++) {
                if (tournament(oddsRows, i).equals(t)) blended[i] = Blending.market(modelOdds[i], market[i], coef);
            }
        }
        double modelLoss = Metrics.meanLogLoss(modelOdds, oy);
        double blendLoss = Metrics.meanLogLoss(blended, oy);
        double[] marketCoef = Blending.fitMarket(modelOdds, market, oy);
        boolean useMarket = modelLoss - blendLoss > TIE;

        // 5. Sugerencias: frecuencias normales de los últimos 7 años, sin incluir la validación
        LocalDate baseFrom = valStart.minusYears(7);
        List<Match> baseMatches = visible.stream()
                .filter(m -> m.date().isBefore(valStart) && !m.date().isBefore(baseFrom)).toList();
        var base = PickRules.baseRates(baseMatches);
        List<ScoreMatrix> matrices = new ArrayList<>();
        for (int i = 0; i < val.size(); i++) matrices.add(val.get(i).matrix().withOutcome(final1x2[i]));
        var rules = PickRules.fit(matrices, val.stream().map(Row::match).toList(), base);

        // Margen de seguridad: el que tenga el mejor límite inferior del ROI; si ninguno tiene 30 apuestas, el mayor.
        Map<String, BlockBootstrap.Interval> roi = new LinkedHashMap<>();
        double margin = 0.10;
        double bestLow = Double.NEGATIVE_INFINITY;
        for (double m : new double[] {0.10, 0.05}) { // nunca 0: siempre hay margen
            ValueSimulation sim = ValueSimulation.run(oddsRows, modelOdds, m);
            roi.put(String.format("margen %.0f%%: %d apuestas", 100 * m, sim.bets()), sim.roi());
            if (sim.bets() >= PickRules.MIN_TEST_CASES && sim.roi().low() > bestLow) {
                bestLow = sim.roi().low();
                margin = m;
            }
        }

        Map<String, Double> perTournament = new LinkedHashMap<>();
        for (String t : VALIDATION) {
            int[] in = IntStream.range(0, y.length).filter(i -> tournament(val, i).equals(t)).toArray();
            perTournament.put(t, Metrics.meanLogLoss(pick(final1x2, in), pick(y, in)));
        }
        LocalDate end = visible.stream().map(Match::date).max(LocalDate::compareTo).orElseThrow();
        Selection selection = new Selection(Instant.now(), dataSha, end, VALIDATION, TEST, bestDc, members, weights,
                temperatures, chosen, marketCoef, useMarket, base, rules, margin);
        return new Output(selection, grid, dcGrid, reports, Metrics.meanLogLoss(market, oy), modelLoss, blendLoss,
                roi, perTournament);
    }

    /** Para cada torneo, ajusta pesos y temperatura con los demás y predice ese torneo. */
    private static double[][] crossFit(List<double[][]> members, List<Row> val, int[] y) {
        double[][] out = new double[y.length][];
        for (String t : VALIDATION) {
            int[] in = IntStream.range(0, y.length).filter(i -> !tournament(val, i).equals(t)).toArray();
            List<double[][]> train = members.stream().map(p -> pick(p, in)).toList();
            double[] w = Blending.fitWeights(train, pick(y, in));
            double temp = Blending.fitTemperature(pool(train, w), pick(y, in));
            double[][] all = pool(members, w);
            for (int i = 0; i < y.length; i++) {
                if (tournament(val, i).equals(t)) out[i] = Blending.temper(all[i], temp);
            }
        }
        return out;
    }

    static double[][] pool(List<double[][]> members, double[] w) {
        double[][] out = new double[members.get(0).length][];
        for (int i = 0; i < out.length; i++) {
            int row = i;
            out[i] = Blending.pool(w, members.stream().map(p -> p[row]).toList());
        }
        return out;
    }

    private static String tournament(List<Row> rows, int i) { return rows.get(i).match().tournament(); }

    static double[][] pick(double[][] p, int[] idx) {
        return IntStream.of(idx).mapToObj(i -> p[i]).toArray(double[][]::new);
    }

    static int[] pick(int[] y, int[] idx) { return IntStream.of(idx).map(i -> y[i]).toArray(); }

    /** Semilla común de las simulaciones. */
    static long seed() { return ModelFactory.SEED; }
}
