package mx.ligamx.predictor.picks;

import java.util.function.BiPredicate;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.model.ScoreMatrix;

/** Opciones de apuesta a 90 minutos. */
public enum Market {
    HOME(Family.RESULT, "Gana el local", (h, a) -> h > a),
    DRAW(Family.RESULT, "Empate", (h, a) -> h.intValue() == a.intValue()),
    AWAY(Family.RESULT, "Gana el visitante", (h, a) -> h < a),
    HOME_OR_DRAW(Family.DOUBLE_CHANCE, "Local o empate (1X)", (h, a) -> h >= a),
    HOME_OR_AWAY(Family.DOUBLE_CHANCE, "Local o visitante (12)", (h, a) -> h.intValue() != a.intValue()),
    DRAW_OR_AWAY(Family.DOUBLE_CHANCE, "Empate o visitante (X2)", (h, a) -> h <= a),
    OVER_1_5(Family.GOALS, "Más de 1.5 goles", (h, a) -> h + a > 1.5),
    UNDER_1_5(Family.GOALS, "Menos de 1.5 goles", (h, a) -> h + a < 1.5),
    OVER_2_5(Family.GOALS, "Más de 2.5 goles", (h, a) -> h + a > 2.5),
    UNDER_2_5(Family.GOALS, "Menos de 2.5 goles", (h, a) -> h + a < 2.5),
    OVER_3_5(Family.GOALS, "Más de 3.5 goles", (h, a) -> h + a > 3.5),
    UNDER_3_5(Family.GOALS, "Menos de 3.5 goles", (h, a) -> h + a < 3.5),
    BTTS_YES(Family.BTTS, "Ambos anotan: sí", (h, a) -> h > 0 && a > 0),
    BTTS_NO(Family.BTTS, "Ambos anotan: no", (h, a) -> h == 0 || a == 0);

    public enum Family {
        RESULT("Resultado (1X2)"), DOUBLE_CHANCE("Doble oportunidad"), GOALS("Más/menos goles"), BTTS("Ambos anotan");

        public final String label;

        Family(String label) { this.label = label; }
    }

    public final Family family;
    public final String label;
    private final BiPredicate<Integer, Integer> wins;

    Market(Family family, String label, BiPredicate<Integer, Integer> wins) {
        this.family = family;
        this.label = label;
        this.wins = wins;
    }

    public double probability(ScoreMatrix m) { return m.sum(wins); }

    public boolean won(int homeGoals, int awayGoals) { return wins.test(homeGoals, awayGoals); }

    public boolean won(Match m) { return won(m.homeGoals(), m.awayGoals()); }
}
