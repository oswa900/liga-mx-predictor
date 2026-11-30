package mx.ligamx.predictor.domain;

import java.time.LocalDate;

/**
 * Lo que se sabe de un partido antes de jugarse.
 *
 * @param aggregateLead ventaja global del local antes de la vuelta; null si no aplica o no se conoce
 */
public record MatchContext(String tournament, LocalDate date, String home, String away, Stage stage,
                           Integer matchday, int leg, Integer aggregateLead) {
    public static MatchContext of(Match m) {
        return new MatchContext(m.tournament(), m.date(), m.home(), m.away(), m.stage(), m.matchday(), m.leg(), null);
    }
}
