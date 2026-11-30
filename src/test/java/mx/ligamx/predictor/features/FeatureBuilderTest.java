package mx.ligamx.predictor.features;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.MatchContext;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.model.DixonColesModel;
import org.apache.commons.math3.distribution.PoissonDistribution;
import org.apache.commons.math3.random.Well19937c;
import org.junit.jupiter.api.Test;

class FeatureBuilderTest {
    private static final String[] T = {"t0", "t1", "t2", "t3", "t4", "t5"};
    private static final LocalDate START = LocalDate.of(2020, 1, 4);
    private final FeatureBuilder builder = new FeatureBuilder(DixonColesModel.Config.DEFAULT);

    private static Match match(LocalDate d, String h, String a, int hg, int ag, Stage s, int leg) {
        return new Match("2020-A", d, null, h, a, hg, ag, s, s == Stage.REGULAR ? 1 : null, leg,
                Match.Confidence.CONFIRMED, "A+B", "", 10_000, 4, 0, null);
    }

    private static List<Match> season() {
        List<Match> out = new ArrayList<>();
        Random r = new Random(3);
        for (int w = 0; w < 30; w++) {
            for (int k = 0; k < 3; k++) {
                String h = T[(w + k) % 6];
                String a = T[(w + k + 3) % 6];
                out.add(match(START.plusDays(7L * w), h, a, r.nextInt(4), r.nextInt(3), Stage.REGULAR, 0));
            }
        }
        return out;
    }

    @Test
    void changingSameDayOrFutureResultsNeverChangesFeatures() {
        List<Match> original = season();
        LocalDate day = START.plusDays(7L * 20);
        List<Match> changed = original.stream()
                .map(m -> m.date().isBefore(day) ? m : match(m.date(), m.home(), m.away(), 9, 0, Stage.REGULAR, 0))
                .toList();
        var a = rowsOn(original, day);
        var b = rowsOn(changed, day);
        assertEquals(3, a.size());
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.get(i).features().toString(), b.get(i).features().toString());
            assertArrayEquals(a.get(i).matrix().outcome(), b.get(i).matrix().outcome(), 0);
        }
        // Control: la prueba sí detecta cambios en el pasado.
        List<Match> past = new ArrayList<>(original);
        Match old = past.get(57);
        past.set(57, match(old.date(), old.home(), old.away(), 9, 0, Stage.REGULAR, 0));
        assertTrue(old.date().isBefore(day));
        assertNotEquals(a.toString(), rowsOn(past, day).toString());
    }

    private List<FeatureBuilder.Row> rowsOn(List<Match> m, LocalDate day) {
        return builder.build(m, START.plusDays(70)).stream().filter(r -> r.match().date().equals(day)).toList();
    }

    @Test
    void trainingAndPredictionUseTheSameCalculation() {
        List<Match> all = season();
        LocalDate day = START.plusDays(7L * 25);
        var prepared = builder.prepare(all, day);
        for (var row : rowsOn(all, day)) {
            var snap = prepared.snapshot(MatchContext.of(row.match()));
            assertEquals(row.features().keySet().toString(), snap.features().keySet().toString());
            row.features().forEach((k, v) -> assertEquals(v, snap.features().get(k), 2e-3, k));
        }
    }

    @Test
    void secondLegUsesAggregateFromHomePointOfView() {
        FeatureState s = new FeatureState();
        s.add(match(START, "t1", "t0", 1, 3, Stage.SEMIFINAL, 1));
        MatchContext c = new MatchContext("2020-A", START.plusDays(3), "t0", "t1", Stage.SEMIFINAL, null, 2, null);
        assertEquals(2, s.aggregateLead(c));
        assertEquals(2.0, s.features(c).get("stage_lead"));
        MatchContext unknown = new MatchContext("2020-A", START.plusDays(3), "t2", "t3", Stage.SEMIFINAL, null, 2, null);
        assertTrue(Double.isNaN(s.features(unknown).get("stage_lead")), "una ida desconocida no equivale a 0-0");
    }

    @Test
    void returningTeamMovesTowardsTheMean() {
        EloTracker elo = new EloTracker();
        for (int i = 0; i < 20; i++) elo.update("x", "y", 3, 0, START.plusDays(i));
        double before = elo.rating("x", START.plusDays(30));
        double after = elo.rating("x", START.plusYears(8));
        assertTrue(before > 1550 && after < before && after < 1480);
    }

    @Test
    void dixonColesRecoversSimulatedStrengths() {
        Well19937c rng = new Well19937c(11);
        double[] attack = {0.35, 0.2, 0, 0, -0.2, -0.35};
        List<Match> sim = new ArrayList<>();
        for (int round = 0; round < 60; round++) {
            for (int h = 0; h < 6; h++) {
                for (int a = 0; a < 6; a++) {
                    if (h == a) continue;
                    int hg = new PoissonDistribution(rng, Math.exp(0.1 + 0.25 + attack[h]), 1e-12, 1000).sample();
                    int ag = new PoissonDistribution(rng, Math.exp(0.1 + attack[a]), 1e-12, 1000).sample();
                    sim.add(match(START.plusDays(round), T[h], T[a], hg, ag, Stage.REGULAR, 0));
                }
            }
        }
        var dc = DixonColesModel.fit(sim, START.plusDays(61), new DixonColesModel.Config(5000, 0.5, 0.1), null);
        assertEquals(0.25, dc.params().home(), 0.08);
        assertEquals(0, dc.params().rho(), 0.06);
        double[] strong = dc.rates("t0", "t5");
        assertEquals(Math.exp(0.1 + 0.25 + 0.35), strong[0], 0.25);
        assertEquals(Math.exp(0.1 - 0.35), strong[1], 0.15);
        double[] p = dc.matrix("nuevo", "t0").outcome();
        assertEquals(1, p[0] + p[1] + p[2], 1e-9);
    }

    @Test
    void adjustedMatrixMatchesOutcomeAndKeepsHighScores() {
        var m = mx.ligamx.predictor.model.ScoreMatrix.dixonColes(6, 5, -0.05);
        assertEquals(1, m.sum((i, j) -> true), 1e-12);
        double[] target = {0.2, 0.3, 0.5};
        var adjusted = m.withOutcome(target);
        assertArrayEquals(target, adjusted.outcome(), 1e-12);
        assertEquals(1, adjusted.over(2.5) + adjusted.sum((i, j) -> i + j < 2.5), 1e-12);
    }
}
