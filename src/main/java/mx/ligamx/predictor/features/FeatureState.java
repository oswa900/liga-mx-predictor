package mx.ligamx.predictor.features;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.domain.Stage;

/** Historial conocido hasta un momento. Las variables dependen solo de los partidos ya incorporados. */
public class FeatureState {
    /** Un partido visto desde un equipo. {@code surprise} = resultado obtenido − esperado por Elo. */
    private record Game(LocalDate date, String opponent, boolean home, int gf, int ga, double surprise,
                        Integer attendance, Integer cards) {
        double points() { return gf > ga ? 3 : gf == ga ? 1 : 0; }
    }

    private static final class Standing {
        int played;
        int points;
        int goalDiff;
        int goalsFor;
    }

    /** Partidos de referencia para acercar al promedio los valores con pocos datos. */
    private static final double SHRINK_HOME = 20;
    private static final double SHRINK_H2H = 5;

    private final EloTracker elo = new EloTracker();
    private final Map<String, List<Game>> games = new HashMap<>();
    private final Map<String, Map<String, Standing>> tables = new HashMap<>();
    private final Map<String, Match> firstLegs = new HashMap<>();

    public void add(Match m) {
        double expected = elo.expectedHome(m.home(), m.away(), m.date());
        double actual = m.outcome() == 0 ? 1 : m.outcome() == 1 ? 0.5 : 0;
        Integer cards = m.yellows() == null || m.reds() == null ? null : m.yellows() + 2 * m.reds();
        games(m.home()).add(new Game(m.date(), m.away(), true, m.homeGoals(), m.awayGoals(), actual - expected,
                m.attendance(), cards));
        games(m.away()).add(new Game(m.date(), m.home(), false, m.awayGoals(), m.homeGoals(), expected - actual,
                null, cards));
        elo.update(m.home(), m.away(), m.homeGoals(), m.awayGoals(), m.date());
        if (m.stage() == Stage.REGULAR) {
            standing(m.tournament(), m.home(), m.homeGoals(), m.awayGoals());
            standing(m.tournament(), m.away(), m.awayGoals(), m.homeGoals());
        } else if (m.stage().twoLegged() && m.leg() == 1) {
            firstLegs.put(tie(m.tournament(), m.stage(), m.home(), m.away()), m);
        }
    }

    private List<Game> games(String team) { return games.computeIfAbsent(team, k -> new ArrayList<>()); }

    private void standing(String tournament, String team, int gf, int ga) {
        Standing s = tables.computeIfAbsent(tournament, k -> new HashMap<>())
                .computeIfAbsent(team, k -> new Standing());
        s.played++;
        s.points += gf > ga ? 3 : gf == ga ? 1 : 0;
        s.goalDiff += gf - ga;
        s.goalsFor += gf;
    }

    private static String tie(String tournament, Stage stage, String firstHome, String firstAway) {
        return tournament + "|" + stage + "|" + firstHome + "|" + firstAway;
    }

    /** Ventaja global del local antes de la vuelta; null si no es vuelta o no se conoce la ida. */
    public Integer aggregateLead(MatchContext c) {
        if (c.leg() != 2 || !c.stage().twoLegged()) return null;
        if (c.aggregateLead() != null) return c.aggregateLead();
        Match first = firstLegs.get(tie(c.tournament(), c.stage(), c.away(), c.home()));
        return first == null ? null : first.awayGoals() - first.homeGoals();
    }

    public int gamesPlayed(String team) { return games.getOrDefault(team, List.of()).size(); }

    /** Partidos del equipo desde una fecha. */
    public long gamesSince(String team, LocalDate from) {
        return games.getOrDefault(team, List.of()).stream().filter(g -> !g.date().isBefore(from)).count();
    }

    /** Último partido del equipo; null si no tiene historial. */
    public LocalDate lastGame(String team) {
        List<Game> g = games.getOrDefault(team, List.of());
        return g.isEmpty() ? null : g.get(g.size() - 1).date();
    }

    /** Variables en orden fijo. NaN = dato faltante. */
    public Map<String, Double> features(MatchContext c) {
        Map<String, Double> f = new LinkedHashMap<>();
        double eh = elo.rating(c.home(), c.date());
        double ea = elo.rating(c.away(), c.date());
        f.put("elo_home", eh);
        f.put("elo_away", ea);
        f.put("elo_diff", eh - ea);

        List<Game> h = games.getOrDefault(c.home(), List.of());
        List<Game> a = games.getOrDefault(c.away(), List.of());
        for (int n : new int[] {5, 10, 20}) {
            side(f, "form_pts" + n, h, a, n, Game::points);
            side(f, "form_gf" + n, h, a, n, Game::gf);
            side(f, "form_ga" + n, h, a, n, Game::ga);
        }
        f.put("form_ewm_gd_home", ewm(h));
        f.put("form_ewm_gd_away", ewm(a));
        side(f, "form_clean10", h, a, 10, g -> g.ga() == 0 ? 1 : 0);
        side(f, "form_draw20", h, a, 20, g -> g.gf() == g.ga() ? 1 : 0);
        side(f, "form_over20", h, a, 20, g -> g.gf() + g.ga() > 2.5 ? 1 : 0);
        side(f, "form_btts20", h, a, 20, g -> g.gf() > 0 && g.ga() > 0 ? 1 : 0);
        side(f, "form_vs_elo10", h, a, 10, Game::surprise);

        List<Game> hh = h.stream().filter(Game::home).toList();
        List<Game> aa = a.stream().filter(g -> !g.home()).toList();
        f.put("venue_pts_home", last(hh, 10, Game::points));
        f.put("venue_pts_away", last(aa, 10, Game::points));
        f.put("venue_gd_home", last(hh, 10, g -> g.gf() - g.ga()));
        f.put("venue_gd_away", last(aa, 10, g -> g.gf() - g.ga()));
        f.put("venue_home_edge", shrunk(hh, 40, SHRINK_HOME));
        f.put("venue_away_edge", shrunk(aa, 40, SHRINK_HOME));

        Map<String, Standing> table = tables.getOrDefault(c.tournament(), Map.of());
        f.put("table_ppg_home", ppg(table.get(c.home())));
        f.put("table_ppg_away", ppg(table.get(c.away())));
        f.put("table_pos_diff", position(table, c.away()) - position(table, c.home()));
        f.put("table_matchday", c.matchday() != null ? c.matchday() : c.stage().playoff() ? 18 : Double.NaN);
        f.put("table_clausura", c.tournament().endsWith("-C") ? 1.0 : 0.0);

        Integer lead = aggregateLead(c);
        f.put("stage_playoff", c.stage() == Stage.UNKNOWN ? Double.NaN : c.stage().playoff() ? 1.0 : 0.0);
        f.put("stage_playin", c.stage() == Stage.PLAYIN ? 1.0 : 0.0);
        f.put("stage_leg1", c.leg() == 1 ? 1.0 : 0.0);
        f.put("stage_leg2", c.leg() == 2 ? 1.0 : 0.0);
        f.put("stage_lead", c.leg() != 2 ? 0.0 : lead == null ? Double.NaN : Math.max(-3, Math.min(3, lead)));

        f.put("rest_days_home", rest(h, c.date()));
        f.put("rest_days_away", rest(a, c.date()));
        f.put("rest_load_home", load(h, c.date()));
        f.put("rest_load_away", load(a, c.date()));

        List<Game> h2h = h.stream().filter(g -> g.opponent().equals(c.away())).toList();
        f.put("h2h_edge", shrunk(h2h, 5, SHRINK_H2H));
        f.put("history_home", Math.log1p(Math.min(200, h.size())));
        f.put("history_away", Math.log1p(Math.min(200, a.size())));

        f.put("extra_attendance", last(hh.stream().filter(g -> g.attendance() != null).toList(), 5,
                g -> g.attendance() / 1000.0));
        f.put("extra_cards_home", last(h.stream().filter(g -> g.cards() != null).toList(), 10, Game::cards));
        f.put("extra_cards_away", last(a.stream().filter(g -> g.cards() != null).toList(), 10, Game::cards));
        return f;
    }

    private static void side(Map<String, Double> f, String name, List<Game> h, List<Game> a, int n,
                             ToDoubleFunction<Game> v) {
        f.put(name + "_home", last(h, n, v));
        f.put(name + "_away", last(a, n, v));
    }

    /** Promedio de los últimos n; NaN si hay menos de 3, porque sería casi solo ruido. */
    private static double last(List<Game> g, int n, ToDoubleFunction<Game> v) {
        int from = Math.max(0, g.size() - n);
        if (g.size() - from < 3) return Double.NaN;
        return g.subList(from, g.size()).stream().mapToDouble(v).average().orElse(Double.NaN);
    }

    private static double ewm(List<Game> g) {
        if (g.size() < 3) return Double.NaN;
        double sum = 0;
        double weight = 0;
        double w = 1;
        for (int i = g.size() - 1; i >= Math.max(0, g.size() - 30); i--) {
            sum += w * (g.get(i).gf() - g.get(i).ga());
            weight += w;
            w *= 0.9;
        }
        return sum / weight;
    }

    /** Media de la sorpresa frente a Elo, acercada a 0 cuando hay pocos partidos. */
    private static double shrunk(List<Game> g, int n, double prior) {
        List<Game> recent = g.subList(Math.max(0, g.size() - n), g.size());
        return recent.stream().mapToDouble(Game::surprise).sum() / (recent.size() + prior);
    }

    private static double ppg(Standing s) { return s == null ? Double.NaN : (double) s.points / s.played; }

    private static double position(Map<String, Standing> table, String team) {
        Standing me = table.get(team);
        if (me == null) return Double.NaN;
        return 1 + table.values().stream().filter(s -> s != me && better(s, me)).count();
    }

    private static boolean better(Standing x, Standing y) {
        if (x.points != y.points) return x.points > y.points;
        if (x.goalDiff != y.goalDiff) return x.goalDiff > y.goalDiff;
        return x.goalsFor > y.goalsFor;
    }

    private static double rest(List<Game> g, LocalDate date) {
        if (g.isEmpty()) return Double.NaN;
        return Math.min(21, ChronoUnit.DAYS.between(g.get(g.size() - 1).date(), date));
    }

    private static double load(List<Game> g, LocalDate date) {
        int n = 0;
        for (int i = g.size() - 1; i >= 0 && ChronoUnit.DAYS.between(g.get(i).date(), date) <= 14; i--) n++;
        return n;
    }
}
