package mx.ligamx.predictor.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Partido tal como lo publica una fuente, con los equipos ya identificados.
 *
 * @param date       fecha local publicada; en A y C, fecha en Ciudad de México
 * @param kickoff    instante de inicio; solo en fuentes con zona horaria conocida (A y C)
 * @param homeGoals  goles a 90 minutos + compensación; null si no se pueden confirmar
 */
public record RawMatch(Source source, String tournament, LocalDate date, LocalTime time, Instant kickoff,
                       String home, String away, Integer homeGoals, Integer awayGoals, Status status,
                       boolean extraTime, Stage stage, Integer matchday,
                       Integer attendance, Integer yellows, Integer reds, Odds odds) {
    public enum Status { PLAYED, SCHEDULED, CANCELLED, AWARDED }

    public boolean hasScore() { return homeGoals != null && awayGoals != null; }

    public String score() { return hasScore() ? homeGoals + "-" + awayGoals : "?"; }
}
