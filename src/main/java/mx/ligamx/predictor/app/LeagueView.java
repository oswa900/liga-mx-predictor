package mx.ligamx.predictor.app;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Stage;

/** Resultados, rachas y tabla general para la web. Solo usa partidos aceptados y marcadores a 90 minutos. */
public final class LeagueView {
    private static final int FORM = 5;

    /** @param extraTime true si después hubo prórroga, que no se incluye en el marcador */
    public record Result(LocalDate date, String tournament, String home, String away, int homeGoals, int awayGoals,
                         Stage stage, int leg, boolean extraTime) {}

    /** Datos de contexto de un partido, del más reciente al más antiguo. */
    public record Context(List<Result> home, List<Result> away, List<Result> headToHead) {}

    /** @param form G, E o P, del más antiguo al más reciente */
    public record Row(int position, String team, int played, int won, int drawn, int lost, int goalsFor,
                      int goalsAgainst, int points, List<String> form) {}

    /** @param updated fecha del último partido incluido */
    public record Standings(String tournament, LocalDate updated, List<Row> rows) {}

    private LeagueView() {}

    public static List<Result> recent(List<Match> matches, int n) { return last(matches, n, m -> true); }

    public static Context context(List<Match> matches, String home, String away) {
        return new Context(last(matches, FORM, m -> plays(m, home)), last(matches, FORM, m -> plays(m, away)),
                last(matches, FORM, m -> plays(m, home) && plays(m, away)));
    }

    private static boolean plays(Match m, String team) { return m.home().equals(team) || m.away().equals(team); }

    private static List<Result> last(List<Match> matches, int n, Predicate<Match> filter) {
        return matches.stream().filter(filter)
                .sorted(Comparator.comparing(Match::date)
                        .thenComparing(Match::kickoff, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .limit(n)
                .map(m -> new Result(m.date(), m.tournament(), m.home(), m.away(), m.homeGoals(), m.awayGoals(),
                        m.stage(), m.leg(), m.flags().contains("EXTRA_TIME"))).toList();
    }

    private static final class Acc {
        int won;
        int drawn;
        int lost;
        int gf;
        int ga;
        final List<String> form = new ArrayList<>();

        void add(int scored, int conceded) {
            gf += scored;
            ga += conceded;
            if (scored > conceded) {
                won++;
                form.add("G");
            } else if (scored == conceded) {
                drawn++;
                form.add("E");
            } else {
                lost++;
                form.add("P");
            }
        }

        int points() { return 3 * won + drawn; }
    }

    /**
     * Tabla del torneo más reciente (solo fase regular). Ordena por puntos, diferencia y goles a favor;
     * no aplica los demás criterios oficiales de desempate.
     */
    public static Standings standings(List<Match> matches) {
        List<Match> regular = matches.stream().filter(m -> m.stage() == Stage.REGULAR)
                .sorted(Comparator.comparing(Match::date)).toList();
        if (regular.isEmpty()) return new Standings(null, null, List.of());
        Match latest = regular.get(regular.size() - 1);
        Map<String, Acc> teams = new HashMap<>();
        for (Match m : regular) {
            if (!m.tournament().equals(latest.tournament())) continue;
            teams.computeIfAbsent(m.home(), k -> new Acc()).add(m.homeGoals(), m.awayGoals());
            teams.computeIfAbsent(m.away(), k -> new Acc()).add(m.awayGoals(), m.homeGoals());
        }
        List<Map.Entry<String, Acc>> order = new ArrayList<>(teams.entrySet());
        order.sort(Comparator.comparingInt((Map.Entry<String, Acc> e) -> -e.getValue().points())
                .thenComparingInt(e -> e.getValue().ga - e.getValue().gf)
                .thenComparingInt(e -> -e.getValue().gf)
                .thenComparing(Map.Entry::getKey));
        List<Row> rows = new ArrayList<>();
        for (var e : order) {
            Acc a = e.getValue();
            rows.add(new Row(rows.size() + 1, e.getKey(), a.form.size(), a.won, a.drawn, a.lost, a.gf, a.ga,
                    a.points(), List.copyOf(a.form.subList(Math.max(0, a.form.size() - FORM), a.form.size()))));
        }
        return new Standings(latest.tournament(), latest.date(), rows);
    }
}
