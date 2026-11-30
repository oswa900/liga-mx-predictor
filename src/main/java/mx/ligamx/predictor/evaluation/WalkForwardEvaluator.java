package mx.ligamx.predictor.evaluation;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.model.ModelFactory;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.model.OutcomeModel;

/** Evaluación cronológica: antes de cada torneo, entrena solo con partidos anteriores a su primera fecha. */
public final class WalkForwardEvaluator {
    private WalkForwardEvaluator() {}

    public static List<Row> rowsOf(List<Row> rows, List<String> tournaments) {
        List<Row> out = new ArrayList<>();
        for (String t : tournaments) rows.stream().filter(r -> r.match().tournament().equals(t)).forEach(out::add);
        return out;
    }

    /** Predicciones en el mismo orden que {@link #rowsOf}. */
    public static double[][] predict(ModelSpec spec, List<Row> rows, List<String> tournaments) {
        List<double[]> out = new ArrayList<>();
        for (String t : tournaments) {
            List<Row> target = rowsOf(rows, List.of(t));
            LocalDate first = target.stream().map(r -> r.match().date()).min(LocalDate::compareTo).orElseThrow();
            OutcomeModel model = ModelFactory.train(spec, rows, first);
            for (Row r : target) out.add(model.predict(r));
        }
        return out.toArray(new double[0][]);
    }

    public static int[] outcomes(List<Row> rows) { return rows.stream().mapToInt(r -> r.match().outcome()).toArray(); }
}
