package mx.ligamx.predictor.features;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;

/** Elo con ventaja de local y ajuste por diferencia de goles. */
public class EloTracker {
    public static final double MEAN = 1500;
    /** Un equipo sin historial empieza un poco por debajo del promedio. */
    private static final double NEWCOMER = 1450;
    private static final double K = 20;
    private static final double HOME_ADVANTAGE = 70;
    private static final int ABSENCE_DAYS = 300;

    private final Map<String, Double> ratings = new HashMap<>();
    private final Map<String, LocalDate> last = new HashMap<>();

    /** Quien regresa tras una ausencia larga conserva su Elo, pero se acerca al promedio según el tiempo fuera. */
    public double rating(String team, LocalDate date) {
        Double r = ratings.get(team);
        if (r == null) return NEWCOMER;
        long days = ChronoUnit.DAYS.between(last.get(team), date);
        if (days <= ABSENCE_DAYS) return r;
        double keep = Math.pow(0.5, days / 730.0);
        return NEWCOMER + (r - NEWCOMER) * keep;
    }

    /** Resultado esperado del local (victoria = 1, empate = 0.5). */
    public double expectedHome(String home, String away, LocalDate date) {
        double diff = rating(home, date) + HOME_ADVANTAGE - rating(away, date);
        return 1 / (1 + Math.pow(10, -diff / 400));
    }

    public void update(String home, String away, int hg, int ag, LocalDate date) {
        double h = rating(home, date);
        double a = rating(away, date);
        double expected = expectedHome(home, away, date);
        double actual = hg > ag ? 1 : hg == ag ? 0.5 : 0;
        double margin = 1 + Math.log(Math.max(1, Math.abs(hg - ag)));
        double delta = K * margin * (actual - expected);
        ratings.put(home, h + delta);
        ratings.put(away, a - delta);
        last.put(home, date);
        last.put(away, date);
    }
}
