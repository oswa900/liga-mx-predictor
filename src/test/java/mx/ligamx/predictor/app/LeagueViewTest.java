package mx.ligamx.predictor.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Stage;
import org.junit.jupiter.api.Test;

class LeagueViewTest {
    private static Match m(String tournament, String date, String home, String away, int hg, int ag, Stage stage) {
        return new Match(tournament, LocalDate.parse(date), null, home, away, hg, ag, stage, null, 0,
                Match.Confidence.CONFIRMED, "A+B", stage == Stage.FINAL ? "EXTRA_TIME" : "", null, null, null, null);
    }

    private final List<Match> matches = List.of(
            m("2026-C", "2026-02-01", "a", "b", 9, 0, Stage.REGULAR),
            m("2026-A", "2026-08-01", "a", "b", 1, 0, Stage.REGULAR),
            m("2026-A", "2026-08-08", "b", "c", 3, 0, Stage.REGULAR),
            m("2026-A", "2026-08-15", "c", "a", 2, 2, Stage.REGULAR),
            m("2026-A", "2026-12-10", "b", "a", 5, 0, Stage.FINAL));

    @Test
    void standingsUseOnlyTheLatestRegularSeason() {
        var s = LeagueView.standings(matches);
        assertEquals("2026-A", s.tournament());
        assertEquals(LocalDate.of(2026, 8, 15), s.updated());
        assertEquals(List.of("a", "b", "c"), s.rows().stream().map(LeagueView.Row::team).toList());
        assertEquals(4, s.rows().get(0).points());
        assertEquals(List.of("G", "E"), s.rows().get(0).form());
        assertEquals(3, s.rows().get(1).goalsFor(), "la liguilla no suma en la tabla");
        assertEquals(2, s.rows().get(2).played());
    }

    @Test
    void contextIsNewestFirstAndMarksExtraTime() {
        var c = LeagueView.context(matches, "a", "b");
        assertEquals(3, c.headToHead().size());
        assertTrue(c.headToHead().get(0).extraTime());
        assertEquals(LocalDate.of(2026, 12, 10), c.home().get(0).date());
        assertEquals(2, LeagueView.recent(matches, 2).size());
        assertTrue(LeagueView.standings(List.of()).rows().isEmpty());
    }
}
