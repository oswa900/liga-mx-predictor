package mx.ligamx.predictor.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.RawMatch.Status;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.live.Schedule.TimeStatus;
import mx.ligamx.predictor.util.HttpFetcher;
import mx.ligamx.predictor.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveTest {
    private static final String FAKE_KEY = "clave-falsa-de-prueba";
    private static final Instant NOW = Instant.parse("2026-11-30T21:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final AtomicInteger calls = new AtomicInteger();
    private final List<Long> waits = new ArrayList<>();
    @TempDir Path dir;
    private TeamResolver teams;
    private HttpServer server;
    private volatile int status = 200;
    private volatile int failuresBeforeOk;
    private volatile String body = "[]";
    private volatile String used = "10";

    @BeforeEach
    void setUp() throws Exception {
        teams = new TeamResolver(Path.of("config"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            int n = calls.incrementAndGet();
            int code = n <= failuresBeforeOk ? 429 : status;
            ex.getResponseHeaders().add("x-requests-used", used);
            ex.getResponseHeaders().add("x-requests-remaining", String.valueOf(500 - Integer.parseInt(used)));
            if (code == 429) ex.getResponseHeaders().add("Retry-After", "7");
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() { server.stop(0); }

    private String base() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/"; }

    private HttpFetcher http() { return new HttpFetcher(waits::add, 1); }

    private CreditBudget budget() throws IOException { return new CreditBudget(dir.resolve("credits.json"), clock); }

    private OddsApiClient client(CreditBudget b) { return new OddsApiClient(http(), FAKE_KEY, b, teams, base()); }

    // ---------- Red, clave y créditos ----------

    @Test
    void respects429AndRetryAfterThenSucceeds() throws Exception {
        failuresBeforeOk = 2;
        assertEquals(200, http().get(URI.create(base()), 4).status());
        assertEquals(3, calls.get());
        assertEquals(List.of(7000L, 7000L), waits);
    }

    @Test
    void errorsNeverContainTheKey() throws Exception {
        status = 401;
        IOException denied = assertThrows(IOException.class, () -> client(budget()).events());
        server.stop(0);
        IOException offline = assertThrows(IOException.class, () -> client(budget()).events());
        for (IOException e : List.of(denied, offline)) {
            for (Throwable t = e; t != null; t = t.getCause()) assertFalse(String.valueOf(t).contains(FAKE_KEY));
        }
    }

    @Test
    void historicalEndpointsAreNotAvailable() {
        assertEquals(List.of("events", "odds", "scores"),
                Arrays.stream(OddsApiClient.Endpoint.values()).map(e -> e.path).toList());
        assertTrue(Arrays.stream(OddsApiClient.Endpoint.values()).noneMatch(e -> e.query.contains("historical")));
    }

    @Test
    void paidCallsNeedKnownCreditsAndStopAt450() throws Exception {
        CreditBudget b = budget();
        assertThrows(IOException.class, () -> client(b).odds());
        assertEquals(0, calls.get(), "sin conocer el consumo no se gasta");
        used = "448";
        client(b).events();
        client(b).odds();
        used = "449";
        client(b).events();
        int before = calls.get();
        assertThrows(IOException.class, () -> client(b).odds());
        assertEquals(before, calls.get());
        client(b).events(); // Las consultas gratuitas siguen funcionando.
    }

    @Test
    void failedPaidCallIsReservedAndNotRetried() throws Exception {
        CreditBudget b = budget();
        client(b).events();
        status = 500;
        int before = calls.get();
        assertThrows(IOException.class, () -> client(b).scores());
        assertEquals(before + 1, calls.get());
        assertEquals(12, b.state().used());
    }

    @Test
    void creditsFromAnotherMonthAreUnknown() throws Exception {
        client(budget()).events();
        Clock nextMonth = Clock.fixed(Instant.parse("2026-12-01T00:00:01Z"), ZoneOffset.UTC);
        CreditBudget later = new CreditBudget(dir.resolve("credits.json"), nextMonth);
        assertFalse(later.canSpend(2));
    }

    // ---------- Cuotas y marcadores ----------

    private static String book(String title, String market) {
        return "{\"title\":\"" + title + "\",\"markets\":[" + market + "]}";
    }

    private static String h2h(String key, double h, double d, double a, String updated) {
        return "{\"key\":\"" + key + "\",\"last_update\":\"" + updated + "\",\"outcomes\":["
                + "{\"name\":\"Cruz Azul\",\"price\":" + a + "},{\"name\":\"Toluca\",\"price\":" + h
                + "},{\"name\":\"Draw\",\"price\":" + d + "}]}";
    }

    private static String totals(double line, double over, double under) {
        return "{\"key\":\"totals\",\"last_update\":\"2026-11-30T20:56:00Z\",\"outcomes\":[{\"name\":\"Over\",\"point\":"
                + line + ",\"price\":" + over + "},{\"name\":\"Under\",\"point\":" + line + ",\"price\":" + under + "}]}";
    }

    private LiveData.EventOdds parse(String... books) throws IOException {
        String json = "[{\"id\":\"x\",\"commence_time\":\"2026-12-03T02:00:00Z\",\"home_team\":\"Toluca\","
                + "\"away_team\":\"Cruz Azul\",\"bookmakers\":[" + String.join(",", books) + "]}]";
        return client(budget()).parseOdds(Json.MAPPER.readTree(json)).get(0);
    }

    @Test
    void ignoresLayImpossibleAndNonComparableOdds() throws Exception {
        String t = "2026-11-30T20:56:00Z";
        var o = parse(book("P", h2h("h2h", 2.04, 3.79, 3.4, t)), book("X", h2h("h2h", 1.93, 3.72, 3.42, t)),
                book("G", h2h("h2h", 2.02, 3.75, 3.34, "2026-11-30T20:30:00Z")),
                book("Betfair", h2h("h2h", 1.04, 1.01, 1.04, t) + "," + h2h("h2h_lay", 9, 9, 9, t)),
                book("T1", totals(3.0, 1.86, 1.97)), book("T2", totals(2.5, 1.9, 1.9)),
                book("T3", totals(2.5, 1.95, 1.85)), book("T4", totals(2.5, 1.8, 2.0)));
        assertEquals(3, o.bookmakers());
        assertEquals((2.04 + 1.93 + 2.02) / 3, o.average().home(), 1e-9);
        assertEquals("P", o.best().get(0).bookmaker());
        assertEquals(1, o.totals().size());
        assertEquals(2.5, o.totals().get(0).line());
        assertEquals(Instant.parse("2026-11-30T20:30:00Z"), o.updated(), "cuenta la cuota más antigua");
        assertTrue(o.fresh(Instant.parse("2026-11-30T22:30:00Z")));
        assertFalse(o.fresh(Instant.parse("2026-11-30T22:30:01Z")));
    }

    @Test
    void fewerThanThreeBookmakersIsNotEnough() throws Exception {
        var o = parse(book("P", h2h("h2h", 2.04, 3.79, 3.4, "2026-11-30T20:56:00Z")),
                book("X", h2h("h2h", 0, 3.72, 3.42, "2026-11-30T20:56:00Z")));
        assertNull(o.average());
        assertTrue(o.best().isEmpty());
    }

    @Test
    void onlyCompletedScoresAreReadAndAccumulated() throws Exception {
        String json = "[{\"id\":\"1\",\"commence_time\":\"2026-11-29T01:00:00Z\",\"home_team\":\"Atlas\","
                + "\"away_team\":\"Toluca\",\"completed\":true,\"scores\":[{\"name\":\"Toluca\",\"score\":\"2\"},"
                + "{\"name\":\"Atlas\",\"score\":\"1\"}]},{\"id\":\"2\",\"commence_time\":\"2026-12-02T00:00:00Z\","
                + "\"home_team\":\"Toluca\",\"away_team\":\"Cruz Azul\",\"completed\":false,\"scores\":null},"
                + "{\"id\":\"3\",\"commence_time\":\"2026-12-02T00:00:00Z\",\"home_team\":\"Equipo Nuevo\","
                + "\"away_team\":\"Cruz Azul\",\"completed\":true,\"scores\":[]}]";
        var s = client(budget()).parseScores(Json.MAPPER.readTree(json));
        assertEquals(1, s.size());
        assertEquals(1, s.get(0).homeGoals());
        assertTrue(teams.unknownNames().containsKey("Equipo Nuevo"));
        LiveStore store = new LiveStore(dir);
        store.addScores(s, NOW);
        store.addScores(List.of(), NOW);
        assertEquals(1, store.scoresAsRaw().size());
        assertEquals(LocalDate.of(2026, 11, 28), store.scoresAsRaw().get(0).date());
        assertFalse(Files.readString(dir.resolve("scores.json")).contains(FAKE_KEY));
    }

    // ---------- Calendario ----------

    private static RawMatch wiki(String date, LocalTime time, String home, String away, Status st) {
        return new RawMatch(Source.B, "2026-A", LocalDate.parse(date), time, null, home, away, null, null, st, false,
                Stage.SEMIFINAL, null, null, null, null, null);
    }

    private static LiveData.Event event(String kickoff, String home, String away) {
        return new LiveData.Event("id-" + home, Instant.parse(kickoff), home, away);
    }

    @Test
    void provisionalTimeIsAConflictAndExactTimeIsConfirmed() {
        List<RawMatch> wiki = List.of(wiki("2026-12-02", LocalTime.of(20, 0), "toluca", "cruzazul", Status.SCHEDULED),
                wiki("2026-12-05", LocalTime.of(21, 0), "cruzazul", "toluca", Status.SCHEDULED));
        var provisional = Schedule.build(wiki, List.of(event("2026-12-02T00:00:00Z", "toluca", "cruzazul")),
                List.of(), true, NOW);
        assertEquals(2, provisional.size());
        assertEquals(TimeStatus.CONFLICT, provisional.get(0).status());
        assertEquals(LocalDate.of(2026, 12, 2), provisional.get(0).date());
        assertTrue(provisional.get(0).note().contains("2026-12-01 18:00"));
        assertEquals(1, provisional.get(0).leg());
        assertEquals(2, provisional.get(1).leg());
        assertEquals(TimeStatus.UNCONFIRMED, provisional.get(1).status());

        var confirmed = Schedule.build(wiki, List.of(event("2026-12-03T02:00:00Z", "toluca", "cruzazul")),
                List.of(), true, NOW);
        assertEquals(TimeStatus.CONFIRMED, confirmed.get(0).status());
    }

    @Test
    void duplicateApiEventsBecomeOneConfirmedMatch() {
        // Respuesta real del 30/11/2026: dos partidos repetidos, con hora provisional y con la real.
        List<LiveData.Event> events = List.of(
                new LiveData.Event("p1", Instant.parse("2026-12-02T00:00:00Z"), "toluca", "cruzazul"),
                new LiveData.Event("p2", Instant.parse("2026-12-02T00:00:00Z"), "monterrey", "guadalajara"),
                new LiveData.Event("r1", Instant.parse("2026-12-03T02:00:00Z"), "toluca", "cruzazul"),
                new LiveData.Event("r2", Instant.parse("2026-12-04T03:00:00Z"), "monterrey", "guadalajara"),
                new LiveData.Event("r3", Instant.parse("2026-12-07T02:07:00Z"), "guadalajara", "monterrey"));
        List<RawMatch> wiki = List.of(
                wiki("2026-12-02", LocalTime.of(20, 0), "toluca", "cruzazul", Status.SCHEDULED),
                wiki("2026-12-03", LocalTime.of(21, 0), "monterrey", "guadalajara", Status.SCHEDULED),
                wiki("2026-12-06", LocalTime.of(20, 7), "guadalajara", "monterrey", Status.SCHEDULED));
        var s = Schedule.build(wiki, events, List.of(), true, NOW);
        assertEquals(List.of("r1", "r2", "r3"), s.stream().map(Schedule.Upcoming::eventId).toList());
        assertTrue(s.stream().allMatch(u -> u.status() == TimeStatus.CONFIRMED));
        // Sin Wikipedia tampoco se duplica, y no se da por confirmado.
        var alone = Schedule.build(List.of(), events, List.of(), true, NOW);
        assertEquals(3, alone.size());
        assertTrue(alone.stream().allMatch(u -> u.status() == TimeStatus.UNCONFIRMED));
    }

    @Test
    void sameTeamsWeeksApartAreDifferentMatches() {
        var events = List.of(event("2026-12-03T02:00:00Z", "toluca", "atlas"),
                event("2026-12-13T02:00:00Z", "toluca", "atlas"));
        assertEquals(2, Schedule.unique(events, List.of()).size());
    }

    @Test
    void unknownStageStaysUnconfirmedAndNoMatchesIsValid() {
        var only = Schedule.build(List.of(), List.of(event("2026-12-03T02:00:00Z", "toluca", "atlas")), List.of(),
                true, NOW);
        assertEquals(TimeStatus.UNCONFIRMED, only.get(0).status());
        assertFalse(only.get(0).stageKnown());
        assertTrue(Schedule.build(List.of(), List.of(), List.of(), true, NOW).isEmpty());
    }

    @Test
    void backupFixturesAreNeverLiveOrConfirmed() {
        var fixture = new mx.ligamx.predictor.ingest.FootballDataParser.Fixture(
                Instant.parse("2026-12-03T02:00:00Z"), "toluca", "cruzazul", null);
        List<RawMatch> wiki = List.of(wiki("2026-12-02", LocalTime.of(20, 0), "toluca", "cruzazul", Status.SCHEDULED));
        var s = Schedule.build(wiki, List.of(), List.of(fixture), false, NOW);
        assertEquals(1, s.size());
        assertEquals(TimeStatus.UNCONFIRMED, s.get(0).status());
        assertNull(s.get(0).eventId());
    }
}
