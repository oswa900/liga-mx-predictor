package mx.ligamx.predictor.clean;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Match.Confidence;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.RawMatch.Status;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;

/**
 * Cruza las fuentes. La fecha y el marcador aceptados siempre provienen de las mismas fuentes:
 * nunca se combina la fecha de una con el marcador de otra.
 */
public class MatchReconciler {
    /** Con varios cruces entre los mismos equipos, distancia máxima entre fechas para emparejarlos. */
    private static final int MAX_DAYS = 10;
    /** Último torneo en el que un partido presente solo en E sirve para inicializar. */
    private static final LocalDate WARMUP_END = LocalDate.of(2012, 7, 1);

    public record Rejected(String tournament, LocalDate date, String home, String away, String reason,
                           String detail, boolean inA) {}

    public record Conflict(String tournament, LocalDate date, String home, String away, String accepted,
                           String detail) {}

    public record Result(List<Match> accepted, List<Rejected> rejected, List<Conflict> conflicts) {}

    private final TeamResolver teams;

    public MatchReconciler(TeamResolver teams) { this.teams = teams; }

    public Result reconcile(Collection<RawMatch> raw) {
        Map<String, List<RawMatch>> groups = new TreeMap<>();
        for (RawMatch r : raw) {
            // Los partidos por jugar no son resultados; los cancelados en E tampoco contradicen nada por sí solos.
            if (r.status() == Status.SCHEDULED || r.status() == Status.CANCELLED) continue;
            groups.computeIfAbsent(r.tournament() + "|" + r.home() + "|" + r.away(), k -> new ArrayList<>()).add(r);
        }
        Result out = new Result(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (List<RawMatch> g : groups.values()) {
            for (Map<Source, RawMatch> cluster : clusters(g, out)) decide(cluster, out);
        }
        List<Match> sorted = assignLegs(out.accepted(), raw);
        return new Result(sorted, out.rejected(), out.conflicts());
    }

    /** Agrupa los registros que describen el mismo partido. */
    private List<Map<Source, RawMatch>> clusters(List<RawMatch> group, Result out) {
        Map<Source, List<RawMatch>> bySource = new EnumMap<>(Source.class);
        for (RawMatch r : group) bySource.computeIfAbsent(r.source(), k -> new ArrayList<>()).add(r);
        bySource.values().forEach(l -> l.sort(Comparator.comparing(RawMatch::date)));
        int max = bySource.values().stream().mapToInt(List::size).max().orElse(0);

        List<Map<Source, RawMatch>> clusters = new ArrayList<>();
        if (max == 1) {
            // Un solo cruce por fuente: es el mismo partido aunque las fechas difieran, y esa diferencia es un conflicto.
            Map<Source, RawMatch> c = new EnumMap<>(Source.class);
            bySource.forEach((s, l) -> c.put(s, l.get(0)));
            clusters.add(c);
            return clusters;
        }
        for (Source s : List.of(Source.A, Source.E, Source.B, Source.C)) {
            for (RawMatch r : bySource.getOrDefault(s, List.of())) {
                List<Map<Source, RawMatch>> near = clusters.stream()
                        .filter(c -> !c.containsKey(s) && distance(c, r) <= MAX_DAYS)
                        .sorted(Comparator.comparingLong(c -> distance(c, r))).toList();
                if (near.size() > 1 && distance(near.get(0), r) == distance(near.get(1), r)) {
                    out.rejected().add(rejected(r, "AMBIGUOUS", "Coincide con más de un partido", s == Source.A));
                } else if (!near.isEmpty()) {
                    near.get(0).put(s, r);
                } else {
                    Map<Source, RawMatch> c = new EnumMap<>(Source.class);
                    c.put(s, r);
                    clusters.add(c);
                }
            }
        }
        return clusters;
    }

    private static long distance(Map<Source, RawMatch> cluster, RawMatch r) {
        return cluster.values().stream()
                .mapToLong(x -> Math.abs(ChronoUnit.DAYS.between(x.date(), r.date()))).min().orElse(Long.MAX_VALUE);
    }

    private void decide(Map<Source, RawMatch> c, Result out) {
        RawMatch a = c.get(Source.A);
        RawMatch first = c.values().iterator().next();
        boolean inA = a != null;
        if (c.values().stream().anyMatch(r -> r.status() == Status.AWARDED)) {
            out.rejected().add(rejected(first, "ADMINISTRATIVE", describe(c), inA));
            return;
        }
        boolean extraTime = c.values().stream().anyMatch(RawMatch::extraTime);
        // Un marcador de C puede incluir la prórroga: solo vota si B confirma que no la hubo.
        RawMatch b = c.get(Source.B);
        List<RawMatch> voters = c.values().stream().filter(RawMatch::hasScore)
                .filter(r -> r.source() != Source.C || (b != null && b.hasScore() && !extraTime)).toList();
        List<RawMatch> best = List.of();
        for (RawMatch base : voters) {
            List<RawMatch> agree = voters.stream().filter(v -> v == base || agrees(base, v)).toList();
            // A no se puede usar como puente: todas las fuentes del grupo deben coincidir entre sí.
            boolean clique = agree.stream().allMatch(x -> agree.stream().allMatch(y -> x == y || agrees(x, y)));
            if (clique && agree.size() > best.size()) best = agree;
        }

        if (best.size() >= 2) {
            List<RawMatch> group = best;
            Confidence conf = Confidence.CONFIRMED;
            Match m = build(c, group, conf, extraTime, "");
            out.accepted().add(m);
            boolean dissent = c.values().stream().filter(r -> r.source() != Source.C)
                    .anyMatch(r -> !group.contains(r) && contradicts(group.get(0), r));
            if (dissent) {
                out.conflicts().add(new Conflict(m.tournament(), m.date(), m.home(), m.away(),
                        m.sources() + " " + m.homeGoals() + "-" + m.awayGoals(), describe(c)));
            }
            return;
        }
        if (a != null && a.hasScore()) {
            List<RawMatch> against = c.values().stream()
                    .filter(r -> r != a && r.source() != Source.C && contradicts(a, r)).toList();
            if (against.isEmpty()) {
                String flag = extraTime ? "A_ONLY_90_MIN" : "";
                out.accepted().add(build(c, List.of(a), Confidence.SINGLE_SOURCE, extraTime, flag));
            } else {
                boolean score = against.stream().anyMatch(r -> r.hasScore() && !sameScore(a, r));
                boolean date = against.stream().anyMatch(r -> !sameDate(a, r));
                String reason = score && date ? "SCORE_AND_DATE_MISMATCH" : score ? "SCORE_MISMATCH" : "DATE_MISMATCH";
                out.rejected().add(rejected(a, reason, describe(c), true));
            }
            return;
        }
        RawMatch e = c.get(Source.E);
        if (c.size() == 1 && e != null && e.hasScore() && e.date().isBefore(WARMUP_END)) {
            out.accepted().add(build(c, List.of(e), Confidence.WARMUP, extraTime, ""));
            return;
        }
        String reason = voters.size() > 1 ? "CONFLICT_WITHOUT_A" : "NO_SECOND_SOURCE";
        out.rejected().add(rejected(first, reason, describe(c), false));
    }

    private Match build(Map<Source, RawMatch> all, List<RawMatch> agreed, Confidence conf, boolean extraTime,
                        String flag) {
        // Si A está entre las que coinciden, tiene prioridad porque incluye el instante de inicio.
        RawMatch base = agreed.stream().filter(r -> r.kickoff() != null).findFirst().orElse(agreed.get(0));
        RawMatch e = all.get(Source.E);
        RawMatch b = all.get(Source.B);
        Stage stage = Stage.UNKNOWN;
        Integer matchday = null;
        for (RawMatch r : new RawMatch[] {b, e}) {
            if (r != null && stage == Stage.UNKNOWN && r.stage() != Stage.UNKNOWN) {
                stage = r.stage();
                matchday = r.matchday();
            }
        }
        String src = agreed.stream().map(r -> r.source().name()).sorted().collect(Collectors.joining("+"));
        String flags = extraTime ? (flag.isEmpty() ? "EXTRA_TIME" : "EXTRA_TIME;" + flag) : flag;
        RawMatch a = all.get(Source.A);
        // Las cuotas de A solo se usan si su fecha y marcador son los aceptados.
        boolean useOdds = a != null && agreed.contains(a);
        return new Match(base.tournament(), base.date(), base.kickoff(), base.home(), base.away(),
                base.homeGoals(), base.awayGoals(), stage, matchday, 0, conf, src, flags,
                b == null ? null : b.attendance(), b == null ? null : b.yellows(), b == null ? null : b.reds(),
                useOdds ? a.odds() : null);
    }

    private boolean agrees(RawMatch x, RawMatch y) {
        return x.hasScore() && y.hasScore() && sameScore(x, y) && sameDate(x, y);
    }

    /** Sin marcador a 90' (prórroga sin minutos) solo se puede contradecir la fecha. */
    private boolean contradicts(RawMatch x, RawMatch y) {
        return !sameDate(x, y) || (x.hasScore() && y.hasScore() && !sameScore(x, y));
    }

    private static boolean sameScore(RawMatch x, RawMatch y) {
        return x.homeGoals().equals(y.homeGoals()) && x.awayGoals().equals(y.awayGoals());
    }

    private boolean sameDate(RawMatch x, RawMatch y) {
        return dates(x).stream().anyMatch(dates(y)::contains);
    }

    private Set<LocalDate> dates(RawMatch r) {
        return r.kickoff() == null ? Set.of(r.date())
                : KickoffNormalizer.localDates(r.kickoff(), teams.team(r.home()).zone());
    }

    private static Rejected rejected(RawMatch r, String reason, String detail, boolean inA) {
        return new Rejected(r.tournament(), r.date(), r.home(), r.away(), reason, detail, inA);
    }

    private static String describe(Map<Source, RawMatch> c) {
        return c.values().stream()
                .map(r -> r.source() + "=" + r.date() + " " + r.score()
                        + (r.extraTime() ? " (prórroga)" : "") + (r.status() == Status.AWARDED ? " (administrativo)" : ""))
                .collect(Collectors.joining("; "));
    }

    /**
     * Ida y vuelta según la fecha del partido inverso (mismos equipos, localía cambiada). También se busca entre
     * los registros originales: si la ida fue rechazada o la vuelta no se ha jugado, la otra conserva su lugar.
     */
    static List<Match> assignLegs(List<Match> matches, Collection<RawMatch> raw) {
        List<Match> sorted = new ArrayList<>(matches);
        sorted.sort(Comparator.comparing(Match::date)
                .thenComparing(Match::kickoff, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Match::home));
        Map<String, List<LocalDate>> acceptedDates = new TreeMap<>();
        for (Match m : sorted) {
            if (m.stage().twoLegged()) {
                acceptedDates.computeIfAbsent(key(m.tournament(), m.home(), m.away()), k -> new ArrayList<>())
                        .add(m.date());
            }
        }
        Map<Source, Map<String, List<LocalDate>>> rawDates = new EnumMap<>(Source.class);
        for (RawMatch r : raw) {
            if (r.status() == Status.CANCELLED) continue;
            rawDates.computeIfAbsent(r.source(), k -> new TreeMap<>())
                    .computeIfAbsent(key(r.tournament(), r.home(), r.away()), k -> new ArrayList<>()).add(r.date());
        }
        List<Match> out = new ArrayList<>();
        for (Match m : sorted) {
            out.add(m.stage().twoLegged() ? m.withLeg(leg(m, acceptedDates, rawDates)) : m);
        }
        return out;
    }

    /** 0 si no se puede determinar. */
    private static int leg(Match m, Map<String, List<LocalDate>> accepted,
                           Map<Source, Map<String, List<LocalDate>>> raw) {
        String reverse = key(m.tournament(), m.away(), m.home());
        List<Map<String, List<LocalDate>>> order = new ArrayList<>();
        order.add(accepted);
        for (Source s : List.of(Source.A, Source.B, Source.E)) order.add(raw.getOrDefault(s, Map.of()));
        for (Map<String, List<LocalDate>> source : order) {
            for (LocalDate d : source.getOrDefault(reverse, List.of())) {
                long days = ChronoUnit.DAYS.between(d, m.date());
                if (days != 0 && Math.abs(days) <= MAX_DAYS) return days > 0 ? 2 : 1;
            }
        }
        return 0;
    }

    private static String key(String tournament, String home, String away) {
        return tournament + "|" + home + "|" + away;
    }
}
