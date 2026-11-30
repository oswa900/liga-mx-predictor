package mx.ligamx.predictor.app;

import java.time.LocalDate;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.Stage;

/**
 * Predicción manual. La consola y la web usan las mismas validaciones.
 *
 * @param firstLegHome goles en la ida del equipo que ahora es local
 * @param firstLegAway goles en la ida del equipo que ahora es visitante
 */
public record ManualRequest(String home, String away, LocalDate date, Stage stage, Integer matchday, Integer leg,
                            Integer firstLegHome, Integer firstLegAway, Double oddsHome, Double oddsDraw,
                            Double oddsAway) {

    public MatchContext context(LocalDate today) {
        if (home == null || away == null || date == null) {
            throw new IllegalArgumentException("Indica el equipo local, el visitante y la fecha");
        }
        if (date.isBefore(today)) throw new IllegalArgumentException("La fecha ya pasó");
        if (date.isAfter(today.plusYears(1))) throw new IllegalArgumentException("La fecha es demasiado lejana");
        Stage s = stage == null ? Stage.REGULAR : stage;
        int l = leg == null ? 0 : leg;
        Integer lead = null;
        if (s.twoLegged()) {
            if (l != 1 && l != 2) throw new IllegalArgumentException("Indica si el partido es de ida o vuelta");
            if (l == 2) {
                if (firstLegHome == null || firstLegAway == null) {
                    throw new IllegalArgumentException("Para la vuelta, indica el marcador de la ida");
                }
                goals(firstLegHome);
                goals(firstLegAway);
                lead = firstLegHome - firstLegAway;
            }
        } else {
            l = 0;
        }
        Integer day = s == Stage.REGULAR ? matchday : null;
        if (day != null && (day < 1 || day > 17)) {
            throw new IllegalArgumentException("La jornada debe estar entre 1 y 17");
        }
        String tournament = date.getYear() + (date.getMonthValue() >= 7 ? "-A" : "-C");
        return new MatchContext(tournament, date, home, away, s, day, l, lead);
    }

    /** Cuotas opcionales: se indican las tres o ninguna. */
    public Odds odds() {
        if (oddsHome == null && oddsDraw == null && oddsAway == null) return null;
        Odds o = Odds.of(oddsHome, oddsDraw, oddsAway);
        if (o == null) throw new IllegalArgumentException("Escribe las tres cuotas; cada una debe ser mayor que 1");
        return o;
    }

    private static void goals(int g) {
        if (g < 0 || g > 20) throw new IllegalArgumentException("El marcador de la ida no es válido");
    }
}
