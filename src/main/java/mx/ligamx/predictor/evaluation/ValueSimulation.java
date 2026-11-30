package mx.ligamx.predictor.evaluation;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.features.FeatureBuilder.Row;
import mx.ligamx.predictor.picks.PickRules;

/**
 * Simula 1 unidad por apuesta 1X2 con la cuota promedio de cierre. Es una aproximación: no es la cuota
 * que se habría conseguido en vivo.
 */
public record ValueSimulation(int bets, int wins, BlockBootstrap.Interval roi, int worstStreak) {
    public static ValueSimulation run(List<Row> rows, double[][] p, double margin) {
        List<Double> profit = new ArrayList<>();
        List<LocalDate> dates = new ArrayList<>();
        int wins = 0;
        int streak = 0;
        int worst = 0;
        for (int i = 0; i < rows.size(); i++) {
            Match m = rows.get(i).match();
            Optional<PickRules.Value> v = PickRules.value(p[i], m.odds(), margin);
            if (v.isEmpty()) continue;
            boolean won = v.get().market().won(m);
            profit.add(won ? v.get().odds() - 1 : -1);
            dates.add(m.date());
            if (won) {
                wins++;
                streak = 0;
            } else {
                worst = Math.max(worst, ++streak);
            }
        }
        double[] values = profit.stream().mapToDouble(Double::doubleValue).toArray();
        return new ValueSimulation(values.length, wins, BlockBootstrap.mean(values, dates, Validator.seed()), worst);
    }
}
