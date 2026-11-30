package mx.ligamx.predictor.clean;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.Set;

/** Conversión de horarios. football-data publica en hora de Reino Unido; "hoy" siempre es la fecha de México. */
public final class KickoffNormalizer {
    public static final ZoneId UK = ZoneId.of("Europe/London");
    public static final ZoneId MEXICO = ZoneId.of("America/Mexico_City");

    private KickoffNormalizer() {}

    public static Instant fromUk(LocalDate date, LocalTime time) {
        return date.atTime(time).atZone(UK).toInstant();
    }

    public static LocalDate mexicoDate(Instant kickoff) { return kickoff.atZone(MEXICO).toLocalDate(); }

    /** Fechas locales aceptables: Ciudad de México y la zona del equipo local. */
    public static Set<LocalDate> localDates(Instant kickoff, ZoneId homeZone) {
        Set<LocalDate> s = new LinkedHashSet<>();
        s.add(mexicoDate(kickoff));
        s.add(kickoff.atZone(homeZone).toLocalDate());
        return s;
    }
}
