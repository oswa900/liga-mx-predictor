package mx.ligamx.predictor.features;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.model.DixonColesModel;
import mx.ligamx.predictor.model.ScoreMatrix;

/**
 * Único punto donde se calculan las variables, tanto para entrenar como para predecir.
 * Para cada fecha, primero calcula todas las filas y solo después incorpora los resultados de ese día.
 */
public class FeatureBuilder {
    /**
     * @param matrix marcadores de Dixon-Coles con datos anteriores a la fecha; null durante la inicialización
     */
    public record Row(Match match, Map<String, Double> features, ScoreMatrix matrix) {}

    public record Snapshot(Map<String, Double> features, ScoreMatrix matrix, FeatureState state,
                           DixonColesModel dixonColes) {}

    private final DixonColesModel.Config config;

    public FeatureBuilder(DixonColesModel.Config config) { this.config = config; }

    /** Filas de los partidos desde {@code from}. Los anteriores solo inicializan el historial. */
    public List<Row> build(List<Match> matches, LocalDate from) {
        TreeMap<LocalDate, List<Match>> byDate = byDate(matches);
        List<Match> sorted = byDate.values().stream().flatMap(List::stream).toList();
        FeatureState state = new FeatureState();
        DixonColesModel dc = null;
        List<Row> rows = new ArrayList<>();
        for (var day : byDate.entrySet()) {
            if (!day.getKey().isBefore(from)) {
                dc = DixonColesModel.fit(sorted, day.getKey(), config, dc);
                for (Match m : day.getValue()) {
                    ScoreMatrix matrix = dc.matrix(m.home(), m.away());
                    rows.add(new Row(m, withDixonColes(state.features(MatchContext.of(m)), dc, matrix, m.home(), m.away()),
                            matrix));
                }
            }
            day.getValue().forEach(state::add);
        }
        return rows;
    }

    /** Historial y Dixon-Coles con todos los partidos anteriores a {@code date}; se reutiliza para varios partidos. */
    public Prepared prepare(List<Match> matches, LocalDate date) {
        FeatureState state = new FeatureState();
        List<Match> before = new ArrayList<>();
        byDate(matches).headMap(date).values().forEach(before::addAll);
        before.forEach(state::add);
        return new Prepared(state, DixonColesModel.fit(before, date, config, null));
    }

    public record Prepared(FeatureState state, DixonColesModel dixonColes) {
        public Snapshot snapshot(MatchContext c) {
            ScoreMatrix matrix = dixonColes.matrix(c.home(), c.away());
            return new Snapshot(withDixonColes(state.features(c), dixonColes, matrix, c.home(), c.away()),
                    matrix, state, dixonColes);
        }
    }

    private static Map<String, Double> withDixonColes(Map<String, Double> f, DixonColesModel dc, ScoreMatrix matrix,
                                                      String home, String away) {
        double[] rates = dc.rates(home, away);
        double[] p = matrix.outcome();
        f.put("dc_rate_home", rates[0]);
        f.put("dc_rate_away", rates[1]);
        f.put("dc_logit_home", Math.log(p[0] / p[1]));
        f.put("dc_logit_away", Math.log(p[2] / p[1]));
        return f;
    }

    private static TreeMap<LocalDate, List<Match>> byDate(List<Match> matches) {
        TreeMap<LocalDate, List<Match>> out = new TreeMap<>();
        for (Match m : matches) out.computeIfAbsent(m.date(), k -> new ArrayList<>()).add(m);
        out.values().forEach(l -> l.sort(Comparator.comparing(Match::home)));
        return out;
    }
}
