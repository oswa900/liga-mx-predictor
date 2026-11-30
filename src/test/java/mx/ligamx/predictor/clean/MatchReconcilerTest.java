package mx.ligamx.predictor.clean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.domain.Match.Confidence;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.RawMatch.Status;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MatchReconcilerTest {
    private MatchReconciler reconciler;

    @BeforeEach
    void setUp() throws Exception { reconciler = new MatchReconciler(new TeamResolver(Path.of("config"))); }

    /** En A y C la hora es 20:00 en México. */
    private static RawMatch m(Source s, String date, String home, String away, Integer hg, Integer ag,
                              boolean et, Stage stage) {
        LocalDate d = LocalDate.parse(date);
        boolean instant = s == Source.A || s == Source.C;
        Instant k = instant ? d.atTime(20, 0).atZone(KickoffNormalizer.MEXICO).toInstant() : null;
        String t = d.getYear() + (d.getMonthValue() >= 7 ? "-A" : "-C");
        return new RawMatch(s, t, d, null, k, home, away, hg, ag, Status.PLAYED, et,
                instant ? Stage.UNKNOWN : stage, null, null, null, null,
                s == Source.A ? new Odds(2, 3, 4) : null);
    }

    private static RawMatch m(Source s, String date, int hg, int ag) {
        return m(s, date, "toluca", "atlas", hg, ag, false, Stage.REGULAR);
    }

    @Test
    void twoSourcesConfirmAMatchWithoutAnyStadium() {
        var r = reconciler.reconcile(List.of(m(Source.A, "2025-08-10", 1, 0), m(Source.B, "2025-08-10", 1, 0)));
        assertEquals(Confidence.CONFIRMED, r.accepted().get(0).confidence());
        assertEquals("A+B", r.accepted().get(0).sources());
        assertNotNull(r.accepted().get(0).odds());
    }

    @Test
    void onlyAIsAcceptedAsSingleSource() {
        var r = reconciler.reconcile(List.of(m(Source.A, "2025-08-10", 1, 0)));
        assertEquals(Confidence.SINGLE_SOURCE, r.accepted().get(0).confidence());
    }

    @Test
    void majorityWinsIsLoggedAndDropsOddsFromTheDissentingSource() {
        var r = reconciler.reconcile(List.of(m(Source.A, "2023-05-28", "guadalajara", "tigres", 2, 3, false, Stage.FINAL),
                m(Source.B, "2023-05-28", "guadalajara", "tigres", 2, 2, true, Stage.FINAL),
                m(Source.E, "2023-05-28", "guadalajara", "tigres", 2, 2, true, Stage.FINAL)));
        assertEquals(1, r.accepted().size());
        assertEquals(2, r.accepted().get(0).awayGoals());
        assertEquals("B+E", r.accepted().get(0).sources());
        assertNull(r.accepted().get(0).odds());
        assertEquals(1, r.conflicts().size());
    }

    @Test
    void twoSourcesInConflictAreRejected() {
        var score = reconciler.reconcile(List.of(m(Source.A, "2025-08-10", 1, 0), m(Source.B, "2025-08-10", 2, 0)));
        assertTrue(score.accepted().isEmpty());
        assertEquals("SCORE_MISMATCH", score.rejected().get(0).reason());
        var date = reconciler.reconcile(List.of(m(Source.A, "2025-08-10", 1, 0), m(Source.B, "2025-09-20", 1, 0)));
        assertTrue(date.accepted().isEmpty());
        assertEquals("DATE_MISMATCH", date.rejected().get(0).reason());
    }

    @Test
    void neverMixesDateFromOneSourceWithScoreFromAnother() {
        // A y B coinciden solo en el marcador; A y E coinciden solo en la fecha.
        var r = reconciler.reconcile(List.of(m(Source.A, "2023-08-10", 1, 0),
                m(Source.B, "2023-08-12", 1, 0), m(Source.E, "2023-08-10", 3, 0)));
        assertTrue(r.accepted().isEmpty());
        assertEquals("SCORE_AND_DATE_MISMATCH", r.rejected().get(0).reason());
    }

    @Test
    void unknown90MinuteScoreDoesNotVoteButKeepsTheWarning() {
        var r = reconciler.reconcile(List.of(
                m(Source.A, "2025-12-14", "toluca", "tigres", 2, 1, false, Stage.FINAL),
                m(Source.B, "2025-12-14", "toluca", "tigres", null, null, true, Stage.FINAL)));
        assertEquals(Confidence.SINGLE_SOURCE, r.accepted().get(0).confidence());
        assertTrue(r.accepted().get(0).flags().contains("A_ONLY_90_MIN"));
    }

    @Test
    void administrativeResultIsRejected() {
        RawMatch e = m(Source.E, "2022-03-05", 0, 3);
        RawMatch awarded = new RawMatch(Source.E, e.tournament(), e.date(), null, null, e.home(), e.away(), null, null,
                Status.AWARDED, false, Stage.REGULAR, 9, null, null, null, null);
        var r = reconciler.reconcile(List.of(m(Source.A, "2022-03-05", 0, 3), m(Source.B, "2022-03-05", 0, 3), awarded));
        assertTrue(r.accepted().isEmpty());
        assertEquals("ADMINISTRATIVE", r.rejected().get(0).reason());
    }

    @Test
    void recentMatchNeedsBAndCWithoutExtraTimeAndIsRecheckedWithA() {
        RawMatch b = m(Source.B, "2026-11-29", 2, 2);
        RawMatch c = m(Source.C, "2026-11-29", 2, 2);
        assertEquals("B+C", reconciler.reconcile(List.of(b, c)).accepted().get(0).sources());
        assertTrue(reconciler.reconcile(List.of(c)).accepted().isEmpty(), "C sola es provisional");
        assertTrue(reconciler.reconcile(List.of(b)).accepted().isEmpty());
        RawMatch bExtra = m(Source.B, "2026-11-29", "toluca", "atlas", 2, 2, true, Stage.FINAL);
        assertTrue(reconciler.reconcile(List.of(bExtra, c)).accepted().isEmpty());
        // Llega A con otro marcador: el partido B+C sigue teniendo mayoría, pero el conflicto queda registrado.
        var again = reconciler.reconcile(List.of(m(Source.A, "2026-11-29", 2, 1), b, c));
        assertEquals(1, again.conflicts().size());
        // Con A y B de acuerdo, A aporta el instante y las cuotas.
        assertNotNull(reconciler.reconcile(List.of(m(Source.A, "2026-11-29", 2, 2), b, c)).accepted().get(0).odds());
    }

    @Test
    void onlyEIsUsedJustForWarmupBefore2012() {
        assertEquals(Confidence.WARMUP,
                reconciler.reconcile(List.of(m(Source.E, "2011-08-10", 1, 0))).accepted().get(0).confidence());
        assertTrue(reconciler.reconcile(List.of(m(Source.E, "2020-08-10", 1, 0))).accepted().isEmpty());
    }

    @Test
    void repeatedPairingIsMatchedByDate() {
        var r = reconciler.reconcile(List.of(
                m(Source.A, "2025-08-30", "guadalajara", "cruzazul", 1, 2, false, Stage.REGULAR),
                m(Source.A, "2025-11-27", "guadalajara", "cruzazul", 0, 0, false, Stage.REGULAR),
                m(Source.B, "2025-11-27", "guadalajara", "cruzazul", 0, 0, false, Stage.QUARTERFINAL),
                m(Source.B, "2025-08-30", "guadalajara", "cruzazul", 1, 2, false, Stage.REGULAR)));
        assertEquals(2, r.accepted().size());
        assertEquals(Stage.REGULAR, r.accepted().get(0).stage());
        assertEquals(Stage.QUARTERFINAL, r.accepted().get(1).stage());
    }

    @Test
    void secondLegStaysSecondEvenIfFirstLegWasRejected() {
        List<RawMatch> raw = new ArrayList<>(List.of(
                m(Source.A, "2015-11-26", "puebla", "toluca", 2, 2, false, Stage.QUARTERFINAL),
                m(Source.E, "2015-11-29", "puebla", "toluca", 0, 1, false, Stage.QUARTERFINAL),
                m(Source.A, "2015-11-29", "toluca", "puebla", 1, 0, false, Stage.QUARTERFINAL),
                m(Source.E, "2015-11-29", "toluca", "puebla", 1, 0, false, Stage.QUARTERFINAL)));
        var r = reconciler.reconcile(raw);
        assertEquals(1, r.accepted().size());
        assertEquals(2, r.accepted().get(0).leg());
        assertEquals(1, r.rejected().size());
    }

    @Test
    void qualityGateStopsOnLowCoverageUnknownTeamsOrUnbalancedTotals() {
        var none = new MatchReconciler.Result(List.of(), List.of(), List.of());
        assertFalse(QualityGate.check(Map.of("2025-A", 100), 0, none, Map.of("2025-A", 89), Map.of()).passed());
        assertTrue(QualityGate.check(Map.of("2025-A", 100), 0, none, Map.of("2025-A", 100), Map.of()).passed());
        assertFalse(QualityGate.check(Map.of("2025-A", 100), 0, none, Map.of("2025-A", 99), Map.of()).passed(),
                "falta un partido que no está ni aceptado ni rechazado");
        assertFalse(QualityGate.check(Map.of("2025-A", 100), 0, none, Map.of("2025-A", 100), Map.of("X", 1)).passed());
    }
}
