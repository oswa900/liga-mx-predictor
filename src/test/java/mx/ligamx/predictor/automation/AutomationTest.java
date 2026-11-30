package mx.ligamx.predictor.automation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import mx.ligamx.predictor.app.ManualRequest;
import mx.ligamx.predictor.app.ModelStore;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickLedger;
import mx.ligamx.predictor.picks.PickLedger.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutomationTest {
    @TempDir Path dir;

    /** Reloj que se puede adelantar. */
    private static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-12-02T20:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MovingClock clock = new MovingClock();
    private static final Instant KICKOFF = Instant.parse("2026-12-03T02:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);
    private static final String KEY = "2026-A|SEMIFINAL|toluca|cruzazul";

    private PickLedger ledger() throws IOException { return new PickLedger(dir.resolve("ledger.jsonl"), clock); }

    private boolean publish(PickLedger l, Market m, double p) throws IOException {
        return l.publish(Kind.PREDICTABLE, KEY, KICKOFF, DAY, "toluca", "cruzazul", m, p, null, 0.6, 1.5, "v1");
    }

    private static Match match(LocalDate d, int hg, int ag, String flags) {
        return new Match("2026-A", d, KICKOFF, "toluca", "cruzazul", hg, ag, Stage.SEMIFINAL, null, 1,
                Match.Confidence.CONFIRMED, "B+C", flags, null, null, null, null);
    }

    // ---------- Historial ----------

    @Test
    void ledgerRejectsLatePicksAndKeepsTheLastVersionBeforeKickoff() throws Exception {
        PickLedger l = ledger();
        assertTrue(publish(l, Market.HOME, 0.70));
        assertFalse(publish(l, Market.HOME, 0.702), "un cambio mínimo no crea otro registro");
        assertTrue(publish(l, Market.HOME_OR_DRAW, 0.80));
        clock.now = KICKOFF;
        assertFalse(publish(l, Market.AWAY, 0.90));
        assertFalse(l.withdraw(Kind.PREDICTABLE, KEY));
        assertEquals(2, ledger().entries().size());
        assertEquals(Market.HOME_OR_DRAW, ledger().finals().get("PREDICTABLE|" + KEY).published().market());
    }

    @Test
    void settlesOnlyWithAcceptedMatchesUsing90Minutes() throws Exception {
        PickLedger l = ledger();
        publish(l, Market.HOME, 0.70);
        assertEquals(0, l.settle(List.of(match(DAY, 1, 1, ""))), "no se cierra antes del inicio");
        clock.now = KICKOFF.plusSeconds(3 * 3600);
        assertEquals(0, l.settle(List.of()), "un marcador provisional no llega a los partidos aceptados");
        // 1-1 a los 90 minutos; el local ganó en la prórroga, pero la apuesta se pierde.
        assertEquals(1, l.settle(List.of(match(DAY, 1, 1, "EXTRA_TIME"))));
        assertEquals(0, l.settle(List.of(match(DAY, 1, 1, "EXTRA_TIME"))));
        var settled = ledger().finals().get("PREDICTABLE|" + KEY).settled();
        assertFalse(settled.won());
        assertEquals(1, settled.homeGoals());
    }

    @Test
    void withdrawnPickCountsAsNoSuggestion() throws Exception {
        PickLedger l = ledger();
        publish(l, Market.HOME, 0.70);
        assertTrue(l.withdraw(Kind.PREDICTABLE, KEY));
        clock.now = KICKOFF.plusSeconds(3 * 3600);
        assertEquals(0, l.settle(List.of(match(DAY, 2, 0, ""))));
        assertEquals(PickLedger.Type.WITHDRAWN, ledger().finals().get("PREDICTABLE|" + KEY).published().type());
    }

    @Test
    void editingTheLedgerIsDetected() throws Exception {
        PickLedger l = ledger();
        publish(l, Market.HOME, 0.70);
        publish(l, Market.HOME, 0.80);
        Path f = dir.resolve("ledger.jsonl");
        List<String> lines = Files.readAllLines(f);
        Files.write(f, List.of(lines.get(0).replace("0.7", "0.9"), lines.get(1)));
        assertThrows(IOException.class, this::ledger);
        Files.write(f, List.of(lines.get(1)));
        assertThrows(IOException.class, this::ledger);
    }

    // ---------- Créditos, bloqueo y reentrenamiento ----------

    @Test
    void oddsAreRequestedInTheMorningAndBeforeEachBlockUpToFourTimes() {
        Instant nine = Instant.parse("2026-12-02T15:00:00Z");
        SpendPolicy.Usage none = new SpendPolicy.Usage(null, 0, 0, null, null);
        assertFalse(SpendPolicy.odds(none, List.of(KICKOFF), nine.minusSeconds(60), false));
        assertTrue(SpendPolicy.odds(none, List.of(KICKOFF), nine, false));
        assertFalse(SpendPolicy.odds(none, List.of(), nine, true), "sin partidos hoy no se gasta");
        SpendPolicy.Usage one = new SpendPolicy.Usage(DAY, 1, 0, nine, null);
        assertFalse(SpendPolicy.odds(one, List.of(KICKOFF), nine.plusSeconds(3600), false));
        Instant before = KICKOFF.minusSeconds(80 * 60);
        assertTrue(SpendPolicy.odds(one, List.of(KICKOFF), before, false));
        SpendPolicy.Usage two = new SpendPolicy.Usage(DAY, 2, 0, before, null);
        assertFalse(SpendPolicy.odds(two, List.of(KICKOFF), before.plusSeconds(35 * 60), false));
        assertFalse(SpendPolicy.odds(two, List.of(KICKOFF), before.plusSeconds(60), true), "espera mínima");
        SpendPolicy.Usage four = new SpendPolicy.Usage(DAY, 4, 0, nine, null);
        assertFalse(SpendPolicy.odds(four, List.of(KICKOFF), before, true));
    }

    @Test
    void scoresAreRequestedOnlyAfterMatchesAndTwicePerDay() {
        SpendPolicy.Usage none = new SpendPolicy.Usage(null, 0, 0, null, null);
        Instant finished = KICKOFF.plus(SpendPolicy.FINISHED_AFTER).plusSeconds(1);
        assertFalse(SpendPolicy.scores(none, List.of(KICKOFF), KICKOFF.plusSeconds(3600)));
        assertTrue(SpendPolicy.scores(none, List.of(KICKOFF), finished));
        assertFalse(SpendPolicy.scores(none, List.of(KICKOFF), KICKOFF.plusSeconds(4 * 86400)));
        assertFalse(SpendPolicy.scores(new SpendPolicy.Usage(DAY, 0, 2, null, null), List.of(KICKOFF), finished));
    }

    @Test
    void onlyOneUpdateRunsAtATime() throws Exception {
        Path f = dir.resolve("update.lock");
        try (ProcessLock first = ProcessLock.tryAcquire(f).orElseThrow()) {
            assertTrue(ProcessLock.tryAcquire(f).isEmpty());
        }
        try (ProcessLock again = ProcessLock.tryAcquire(f).orElseThrow()) {
            assertTrue(Files.exists(f));
        }
    }

    @Test
    void retrainsWithNineNewMatchesOrWhenAUsedMatchChanges() {
        List<Match> matches = new ArrayList<>(List.of(match(DAY, 1, 0, "")));
        ModelStore.Meta meta = new ModelStore.Meta("v1", Instant.EPOCH, DAY, 1, ModelStore.trainingSha(matches, DAY),
                List.of(), new double[] {0.4, 0.3, 0.3}, null, null, false, false, false, false);
        assertTrue(RetrainPolicy.decide(matches, null).retrain());
        for (int i = 1; i <= 8; i++) matches.add(match(DAY.plusDays(i), 1, 0, ""));
        assertFalse(RetrainPolicy.decide(matches, meta).retrain());
        matches.add(match(DAY.plusDays(9), 1, 0, ""));
        assertTrue(RetrainPolicy.decide(matches, meta).retrain());
        assertTrue(RetrainPolicy.decide(List.of(match(DAY, 1, 1, "")), meta).retrain());
    }

    @Test
    void failedTrainingKeepsTheActiveModel() throws Exception {
        Files.writeString(dir.resolve("current.json"), "{\"version\":\"v1\",\"previous\":null}");
        ModelStore store = new ModelStore(dir);
        assertThrows(RuntimeException.class, () -> store.train(List.of(), null, null));
        assertEquals("v1", store.currentVersion());
        assertThrows(IOException.class, store::rollback);
        assertEquals("v1", store.currentVersion());
    }

    // ---------- Predicción manual ----------

    private static ManualRequest request(LocalDate date, Stage stage, Integer leg, Integer fh, Integer fa, Double oh) {
        return new ManualRequest("toluca", "atlas", date, stage, null, leg, fh, fa, oh, oh == null ? null : 3.0,
                oh == null ? null : 4.0);
    }

    @Test
    void manualRequestsAreValidated() {
        LocalDate today = LocalDate.of(2026, 11, 30);
        assertThrows(IllegalArgumentException.class,
                () -> request(today.minusDays(1), null, null, null, null, null).context(today));
        assertThrows(IllegalArgumentException.class,
                () -> request(today, Stage.FINAL, null, null, null, null).context(today));
        assertThrows(IllegalArgumentException.class,
                () -> request(today, Stage.FINAL, 2, null, null, null).context(today));
        assertThrows(IllegalArgumentException.class, () -> request(today, null, null, null, null, 1.0).odds());
        assertEquals(-2, request(today, Stage.FINAL, 2, 0, 2, null).context(today).aggregateLead());
        assertNull(request(today, null, null, null, null, null).odds());
        assertEquals("2026-A", request(today, null, null, null, null, null).context(today).tournament());
    }
}
