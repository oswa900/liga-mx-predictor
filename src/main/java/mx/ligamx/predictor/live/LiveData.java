package mx.ligamx.predictor.live;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import mx.ligamx.predictor.domain.Odds;

/** Datos de The Odds API, con los equipos ya identificados. */
public final class LiveData {
    /** Antigüedad máxima de una cuota para usarla en predicciones o valor. */
    public static final Duration MAX_ODDS_AGE = Duration.ofHours(2);
    public static final int MIN_BOOKMAKERS = 3;

    private LiveData() {}

    public record Event(String id, Instant kickoff, String home, String away) {}

    /** Mejor cuota disponible y casa que la ofrece. */
    public record Best(double price, String bookmaker) {}

    /** Promedio de las casas para una línea de goles. */
    public record Total(double line, double over, double under, Best bestOver, Best bestUnder, int bookmakers) {}

    /**
     * Cuotas de un partido.
     *
     * @param average  promedio de casas válidas; null si hay menos de {@link #MIN_BOOKMAKERS}
     * @param best     mejores cuotas en orden local, empate, visitante
     * @param updated  actualización más antigua entre las casas usadas
     */
    public record EventOdds(String eventId, Instant kickoff, String home, String away, Odds average, List<Best> best,
                            int bookmakers, List<Total> totals, Instant updated) {
        public boolean fresh(Instant now) {
            return updated != null && !updated.isAfter(now.plusSeconds(300))
                    && Duration.between(updated, now).compareTo(MAX_ODDS_AGE) <= 0;
        }
    }

    /** Marcador final; puede incluir la prórroga, por eso es provisional. */
    public record Score(String eventId, Instant kickoff, String home, String away, int homeGoals, int awayGoals) {}

    public record Saved<T>(Instant fetchedAt, List<T> items) {}
}
