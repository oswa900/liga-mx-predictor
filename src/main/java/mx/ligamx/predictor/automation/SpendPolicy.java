package mx.ligamx.predictor.automation;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import mx.ligamx.predictor.clean.KickoffNormalizer;

/** Decide cuándo vale la pena gastar créditos. */
public final class SpendPolicy {
    public static final int ODDS_PER_DAY = 4;
    public static final int SCORES_PER_DAY = 2;
    private static final Duration ODDS_GAP = Duration.ofMinutes(30);
    private static final Duration SCORES_GAP = Duration.ofHours(2);
    private static final Duration BEFORE_KICKOFF = Duration.ofMinutes(90);
    /** Duración de un partido con descanso, prórroga y margen para que la API publique el resultado. */
    static final Duration FINISHED_AFTER = Duration.ofMinutes(170);
    private static final LocalTime MORNING = LocalTime.of(9, 0);

    /** Consultas con costo hechas en un día (fecha de México). */
    public record Usage(LocalDate date, int odds, int scores, Instant lastOdds, Instant lastScores) {
        public Usage on(LocalDate today) {
            return today.equals(date) ? this : new Usage(today, 0, 0, lastOdds, lastScores);
        }
    }

    private SpendPolicy() {}

    /**
     * A las 09:00 y cuando falten 90 minutos o menos para un partido cuyo bloque aún no se consultó.
     *
     * @param todayKickoffs inicios de los partidos de hoy que todavía no empiezan
     * @param manual        "Actualizar ahora": no exige un momento concreto, pero respeta los límites
     */
    public static boolean odds(Usage usage, List<Instant> todayKickoffs, Instant now, boolean manual) {
        Usage u = usage.on(KickoffNormalizer.mexicoDate(now));
        if (todayKickoffs.isEmpty() || u.odds() >= ODDS_PER_DAY || tooSoon(u.lastOdds(), now, ODDS_GAP)) return false;
        if (manual) return true;
        boolean morning = u.odds() == 0 && !now.atZone(KickoffNormalizer.MEXICO).toLocalTime().isBefore(MORNING);
        boolean block = todayKickoffs.stream().anyMatch(k -> {
            Instant window = k.minus(BEFORE_KICKOFF);
            return !now.isBefore(window) && now.isBefore(k) && (u.lastOdds() == null || u.lastOdds().isBefore(window));
        });
        return morning || block;
    }

    /** @param pending inicios de partidos sin marcador guardado */
    public static boolean scores(Usage usage, List<Instant> pending, Instant now) {
        Usage u = usage.on(KickoffNormalizer.mexicoDate(now));
        if (u.scores() >= SCORES_PER_DAY || tooSoon(u.lastScores(), now, SCORES_GAP)) return false;
        return pending.stream().anyMatch(k -> now.isAfter(k.plus(FINISHED_AFTER))
                && now.isBefore(k.plus(Duration.ofDays(3))));
    }

    private static boolean tooSoon(Instant last, Instant now, Duration gap) {
        return last != null && Duration.between(last, now).compareTo(gap) < 0;
    }
}
