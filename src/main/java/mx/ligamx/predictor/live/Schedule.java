package mx.ligamx.predictor.live;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.ingest.FootballDataParser.Fixture;
import mx.ligamx.predictor.live.LiveData.Event;

/** Próximos partidos: cruza C (o D como respaldo) con Wikipedia (B). */
public final class Schedule {
    public enum TimeStatus {
        /** C y B coinciden. */
        CONFIRMED,
        /** Las fuentes no coinciden, o la hora parece provisional. */
        CONFLICT,
        /** Solo lo publica una fuente, o es el respaldo D, que no es en vivo. */
        UNCONFIRMED
    }

    /**
     * @param kickoff  mejor horario disponible; null si solo se conoce la fecha
     * @param eventId  identificador en C; null si no está en C
     * @param note     explicación para el usuario; puede estar vacía
     */
    public record Upcoming(String tournament, LocalDate date, Instant kickoff, TimeStatus status, String home,
                           String away, Stage stage, Integer matchday, int leg, String eventId, String sources,
                           String note) {
        public String key() { return tournament + "|" + stage + "|" + home + "|" + away; }

        public boolean stageKnown() { return stage != Stage.UNKNOWN && (!stage.twoLegged() || leg > 0); }
    }

    private static final Duration TOLERANCE = Duration.ofMinutes(45);
    private static final int MAX_DAYS = 10;

    private Schedule() {}

    /**
     * @param raw      registros de todas las fuentes (se usan los de B)
     * @param events   partidos de C; vacío si no está disponible
     * @param fixtures respaldo D; solo se usa si {@code live} es false
     */
    public static List<Upcoming> build(List<RawMatch> raw, List<Event> events, List<Fixture> fixtures, boolean live,
                                       Instant now) {
        LocalDate today = KickoffNormalizer.mexicoDate(now);
        List<RawMatch> wiki = raw.stream().filter(r -> r.source() == Source.B).toList();
        List<RawMatch> scheduled = wiki.stream().filter(r -> r.status() == RawMatch.Status.SCHEDULED).toList();
        record Item(String id, Instant kickoff, String home, String away, String source) {}
        List<Item> items = new ArrayList<>();
        if (live) events.forEach(e -> items.add(new Item(e.id(), e.kickoff(), e.home(), e.away(), "C")));
        else fixtures.forEach(f -> items.add(new Item(null, f.kickoff(), f.home(), f.away(), "D")));

        Set<RawMatch> used = new HashSet<>();
        List<Upcoming> out = new ArrayList<>();
        items.sort(Comparator.comparing(Item::kickoff));
        for (Item i : items) {
            LocalDate date = KickoffNormalizer.mexicoDate(i.kickoff());
            RawMatch b = scheduled.stream().filter(r -> !used.contains(r))
                    .filter(r -> r.home().equals(i.home()) && r.away().equals(i.away()))
                    .filter(r -> Math.abs(ChronoUnit.DAYS.between(r.date(), date)) <= MAX_DAYS)
                    .min(Comparator.comparingLong(r -> Math.abs(ChronoUnit.DAYS.between(r.date(), date)))).orElse(null);
            if (b == null) {
                boolean finished = wiki.stream().anyMatch(r -> r.status() == RawMatch.Status.PLAYED
                        && r.home().equals(i.home()) && r.away().equals(i.away())
                        && Math.abs(ChronoUnit.DAYS.between(r.date(), date)) <= 1);
                if (finished || date.isBefore(today)) continue;
                String t = date.getYear() + (date.getMonthValue() >= 7 ? "-A" : "-C");
                out.add(new Upcoming(t, date, i.kickoff(), TimeStatus.UNCONFIRMED, i.home(), i.away(), Stage.UNKNOWN,
                        null, 0, i.id(), i.source(), "Wikipedia aún no confirma el horario ni la fase"));
                continue;
            }
            used.add(b);
            out.add(merge(b, i.kickoff(), i.id(), i.source(), wiki));
        }
        for (RawMatch b : scheduled) {
            if (!used.contains(b)) {
                out.add(upcoming(b, kickoff(b), TimeStatus.UNCONFIRMED, null, "B", "Horario solo en Wikipedia", wiki));
            }
        }
        return out.stream().filter(u -> !u.date().isBefore(today))
                .sorted(Comparator.comparing(Upcoming::date)
                        .thenComparing(Upcoming::kickoff, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Upcoming::home)).toList();
    }

    private static Upcoming merge(RawMatch b, Instant kickoff, String id, String source, List<RawMatch> wiki) {
        String sources = "B+" + source;
        Instant wikiKickoff = kickoff(b);
        boolean agree = wikiKickoff != null
                && Duration.between(wikiKickoff, kickoff).abs().compareTo(TOLERANCE) <= 0;
        if (agree && source.equals("C")) {
            return upcoming(b, kickoff, TimeStatus.CONFIRMED, id, sources, "", wiki);
        }
        if (agree) {
            return upcoming(b, kickoff, TimeStatus.UNCONFIRMED, id, sources, "Horario de respaldo, no es en vivo", wiki);
        }
        // Se muestra el horario de Wikipedia, pero no se da por confirmado.
        String other = "La otra fuente indica " + kickoff.atZone(KickoffNormalizer.MEXICO).toLocalDateTime()
                .toString().replace('T', ' ');
        String why = placeholder(kickoff) ? other + " (parece una hora provisional)" : other;
        if (wikiKickoff == null && b.date().equals(KickoffNormalizer.mexicoDate(kickoff)) && !placeholder(kickoff)) {
            return upcoming(b, kickoff, TimeStatus.UNCONFIRMED, id, sources, "Wikipedia aún no indica la hora", wiki);
        }
        return upcoming(b, wikiKickoff, TimeStatus.CONFLICT, id, sources, why, wiki);
    }

    /** C usa exactamente las 00:00 UTC cuando todavía no conoce la hora. */
    static boolean placeholder(Instant kickoff) {
        return kickoff.atZone(java.time.ZoneOffset.UTC).toLocalTime().equals(LocalTime.MIDNIGHT);
    }

    /** Wikipedia publica las horas en el horario del centro de México. */
    private static Instant kickoff(RawMatch b) {
        return b.time() == null ? null : b.date().atTime(b.time()).atZone(KickoffNormalizer.MEXICO).toInstant();
    }

    private static Upcoming upcoming(RawMatch b, Instant kickoff, TimeStatus status, String id, String sources,
                                     String note, List<RawMatch> wiki) {
        return new Upcoming(b.tournament(), b.date(), kickoff, status, b.home(), b.away(), b.stage(), b.matchday(),
                leg(b, wiki), id, sources, note);
    }

    private static int leg(RawMatch b, List<RawMatch> wiki) {
        if (!b.stage().twoLegged()) return 0;
        return wiki.stream()
                .filter(r -> r.tournament().equals(b.tournament()) && r.stage() == b.stage()
                        && r.home().equals(b.away()) && r.away().equals(b.home()) && !r.date().equals(b.date()))
                .findFirst().map(r -> r.date().isBefore(b.date()) ? 2 : 1).orElse(0);
    }
}
