package mx.ligamx.predictor.domain;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Partido aceptado, con marcador a 90 minutos.
 *
 * @param date       fecha en Ciudad de México
 * @param kickoff    instante de inicio; null si ninguna fuente fiable lo indica
 * @param leg        1 = ida, 2 = vuelta, 0 = partido único o temporada regular
 * @param sources    fuentes que coinciden en fecha y marcador, por ejemplo "A+E"
 * @param flags      avisos separados por ";", por ejemplo A_ONLY_90_MIN
 */
public record Match(String tournament, LocalDate date, Instant kickoff, String home, String away,
                    int homeGoals, int awayGoals, Stage stage, Integer matchday, int leg,
                    Confidence confidence, String sources, String flags,
                    Integer attendance, Integer yellows, Integer reds, Odds odds) {
    public enum Confidence { CONFIRMED, SINGLE_SOURCE, WARMUP }

    /** 0 = local, 1 = empate, 2 = visitante. */
    public int outcome() { return homeGoals > awayGoals ? 0 : homeGoals == awayGoals ? 1 : 2; }

    public String id() { return date + "_" + home + "_" + away; }

    public Match withLeg(int newLeg) {
        return new Match(tournament, date, kickoff, home, away, homeGoals, awayGoals, stage, matchday, newLeg,
                confidence, sources, flags, attendance, yellows, reds, odds);
    }
}
