package mx.ligamx.predictor.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.RawMatch.Status;
import mx.ligamx.predictor.domain.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ParsersTest {
    private TeamResolver teams;

    @BeforeEach
    void setUp() throws Exception { teams = new TeamResolver(Path.of("config")); }

    // ---------- football-data ----------

    private static final String HEADER =
            "﻿Country,League,Season,Date,Time,Home,Away,HG,AG,Res,AvgCH,AvgCD,AvgCA,,,\n";

    @Test
    void footballDataConvertsUkTimeInWinterAndSummer() throws Exception {
        var r = new FootballDataParser(teams).parseResults(HEADER
                + "Mexico,Liga MX,2023/2024,18/12/2023,01:30,Club America,Tigres UANL,0,0,D,2,3,4,,,\n"
                + "Mexico,Liga MX,2019/2020,20/07/2019,01:00,Puebla,Club Tijuana,1,3,A,2,3,4,,,\n");
        assertTrue(r.bad().isEmpty());
        RawMatch winter = r.matches().get(0);
        assertEquals(LocalDate.of(2023, 12, 17), winter.date());
        assertEquals(LocalTime.of(19, 30), winter.kickoff().atZone(KickoffNormalizer.MEXICO).toLocalTime());
        assertEquals("2023-A", winter.tournament());
        RawMatch summer = r.matches().get(1);
        assertEquals(LocalDate.of(2019, 7, 19), summer.date());
        assertEquals(LocalTime.of(19, 0), summer.kickoff().atZone(KickoffNormalizer.MEXICO).toLocalTime());
    }

    @Test
    void footballDataHandlesApostropheZeroOddsAndBadRows() throws Exception {
        var r = new FootballDataParser(teams).parseResults(HEADER
                + "Mexico,Liga MX,2025/2026,10/01/2026,' 01:00',Toluca,Atlas,1,0,H,0,3,4,,,\n"
                + "Mexico,Liga MX,2025/2026,10/01/2026,01:00,Toluca,Puebla,1,0,A,2,3,4,,,\n"
                + "Mexico,Liga MX,2025/2026,10/01/2026,01:00,Equipo Falso,Puebla,1,0,H,2,3,4,,,\n"
                + "Mexico,Liga MX,2025/2026,31/02/x,01:00,Leon,Puebla,1,0,H,2,3,4,,,\n");
        assertEquals(1, r.matches().size());
        assertNull(r.matches().get(0).odds(), "una cuota 0 es un dato faltante");
        assertEquals(List.of("INCONSISTENT_RESULT", "UNKNOWN_TEAM", "UNREADABLE"),
                r.bad().stream().map(FootballDataParser.BadRow::reason).toList());
        assertTrue(teams.unknownNames().containsKey("Equipo Falso"));
    }

    @Test
    void fixturesListedOn30NovemberAreActuallyPlayedOn29InMexico() throws Exception {
        var f = new FootballDataParser(teams).parseFixtures(
                "Country,League,Date,Time,Home,Away,AvgH,AvgD,AvgA\n"
                + "Mexico,Liga MX,30/11/2026,01:07,Guadalajara Chivas,Pachuca,1.64,3.83,4.46\n"
                + "Mexico,Liga MX,30/11/2026,03:00,Cruz Azul,Club Leon,1.83,3.68,3.83\n"
                + "Brazil,Serie A,30/11/2026,03:00,X,Y,1.83,3.68,3.83\n");
        assertEquals(2, f.size());
        assertTrue(f.stream().allMatch(
                x -> KickoffNormalizer.mexicoDate(x.kickoff()).equals(LocalDate.of(2026, 11, 29))));
    }

    @Test
    void datesAroundMidnightDstAndBorderTimeZones() {
        assertEquals(LocalDate.of(2026, 12, 1), KickoffNormalizer.mexicoDate(Instant.parse("2026-12-02T00:00:00Z")));
        assertEquals(LocalDate.of(2026, 11, 30), KickoffNormalizer.mexicoDate(Instant.parse("2026-12-01T05:59:59Z")));
        assertEquals(LocalDate.of(2026, 12, 1), KickoffNormalizer.mexicoDate(Instant.parse("2026-12-01T06:00:00Z")));
        // México tuvo horario de verano hasta 2022; desde 2023 es UTC-6 todo el año.
        assertEquals(LocalTime.of(19, 0), Instant.parse("2022-07-10T00:00:00Z").atZone(KickoffNormalizer.MEXICO).toLocalTime());
        assertEquals(LocalTime.of(18, 0), Instant.parse("2023-07-10T00:00:00Z").atZone(KickoffNormalizer.MEXICO).toLocalTime());
        // 23:30 en Tijuana (verano, UTC-7) ya es el día siguiente en Ciudad de México.
        assertEquals(2, KickoffNormalizer.localDates(Instant.parse("2025-08-02T06:30:00Z"),
                teams.team("tijuana").zone()).size());
        assertEquals("America/Ciudad_Juarez", teams.team("juarez").zone().getId());
    }

    @Test
    void sameNameCanMeanDifferentFranchisesDependingOnDate() {
        assertEquals("sanluisfc", teams.resolve("Atl. San Luis", LocalDate.of(2012, 9, 1)));
        assertEquals("sanluis", teams.resolve("Atl. San Luis", LocalDate.of(2019, 9, 1)));
        assertEquals("jaguares", teams.resolve("Chiapas", LocalDate.of(2013, 4, 1)));
        assertEquals("chiapas", teams.resolve("Chiapas", LocalDate.of(2014, 4, 1)));
        assertNull(teams.resolve("Atl. San Luis", LocalDate.of(2016, 1, 1)));
        assertEquals("toluca", teams.resolve("  TOLUCA ", LocalDate.of(2026, 1, 1)));
    }

    // ---------- openfootball ----------

    @Test
    void openFootballInheritsDatesAndTimesAndCrossesTheYear() {
        var m = new FootballTxtParser(teams).parse("""
                = Liga MX 2023/24
                # Matches    340

                ▪ Apertura, Matchday 1
                  Fri Jun 30 2023
                    19:00  CF América              v FC Juárez                1-2 (1-0)
                           Mazatlán FC             v CF Pachuca               1-1 (0-1)

                ▪ Clausura, Matchday 1
                  Fri Jan 12
                    19:00  Gallos Blancos          v Deportivo Toluca         2-2 (1-0)
                           Puebla FC               v Cruz Azul                [cancelled]
                           Atlas Guadalajara       v CF América               3-0    [awarded]

                ▪ Clausura Playoffs, Play-in round 1
                  Thu May 9
                    19:00  Puebla FC               v Cruz Azul                0-0

                ▪ Clausura Playoffs, Final
                  Sun May 26
                    19:00  Cruz Azul               v CF América
                """, 2023);
        assertEquals(6, m.size());
        assertEquals(LocalDate.of(2023, 6, 30), m.get(1).date());
        assertEquals(LocalTime.of(19, 0), m.get(1).time());
        assertEquals("2023-A", m.get(1).tournament());
        assertEquals(LocalDate.of(2024, 1, 12), m.get(2).date());
        assertEquals("2024-C", m.get(2).tournament());
        assertEquals(Status.CANCELLED, m.get(3).status());
        assertEquals(Status.AWARDED, m.get(4).status());
        assertFalse(m.get(4).hasScore());
        assertEquals(Stage.PLAYIN, m.get(5).stage());
    }

    @Test
    void openFootballUses90MinuteScore() {
        check("3-0 a.e.t. (0-0)", 0, 0, true);
        check("2-3 a.e.t. (2-2, 2-0)", 2, 2, true);
        check("4-2 pen. 2-1 a.e.t. (2-1, 0-1)", 2, 1, true);
        check("3-1 pen. (1-1, 0-1)", 1, 1, false);
        check("2-1 (0-1)", 2, 1, false);
        check("0-0", 0, 0, false);
    }

    private static void check(String text, int home, int away, boolean et) {
        var s = FootballTxtParser.score(text);
        assertEquals(home, s.home(), text);
        assertEquals(away, s.away(), text);
        assertEquals(et, s.extraTime(), text);
    }

    // ---------- Wikipedia ----------

    @Test
    void wikipediaTableResolvesRowspansAliasesAndMissingResults() {
        String wiki = """
                {| class="wikitable"
                ! colspan="9" | Jornada 3
                |-
                ! width="125" |Local
                ! width="65" |Resultado
                ! width="125" |Visitante
                ! width="130" |Estadio
                ! width="100" |Fecha<ref name="x">nota con 25 de septiembre</ref>
                ! width="40" |Hora
                ! width="50" |Espectadores
                ! width="10" |{{ama}}
                ! width="10" |{{expulsado}}
                |- align="center"
                |[[Club Puebla|Puebla]]
                |[https://www.ligamx.net/cancha/informeArbitral/1/eyJ9/informe-2-5 1 – 3]
                | bgcolor="#d0e7ff" |'''[[Club Tijuana|Tijuana]]'''
                |[[Estadio Azteca|Banorte]]
                | rowspan="3" |19 de julio
                | rowspan="2"|19:00
                |bgcolor="#FF8888"|11{{esd}}433
                |6
                |0
                |- align="center"
                |[[Tigres de la UANL|Tigres]]
                |[http://www.ligamx.net/x/informe-jornada-8-estadio-tudn'''1 - 1''']
                |[[Club León|León]]
                |
                |A puerta cerrada
                |2
                |1
                |- align="center"
                |[[Atlas Fútbol Club|Atlas]]
                |
                |[[Club América|América]]
                |
                |21:00
                |
                |
                |
                |}
                """;
        var m = new WikipediaParser(teams).parse(wiki, "2025-A");
        assertEquals(3, m.size());
        assertEquals("tijuana", m.get(0).away());
        assertEquals("1-3", m.get(0).score());
        assertEquals(11433, m.get(0).attendance());
        assertEquals(6, m.get(0).yellows());
        assertEquals(3, m.get(0).matchday());
        assertEquals("1-1", m.get(1).score());
        assertEquals(LocalDate.of(2025, 7, 19), m.get(1).date());
        assertEquals(LocalTime.of(19, 0), m.get(1).time());
        assertNull(m.get(1).attendance());
        assertEquals(1, m.get(1).reds());
        // Sin estadio ni resultado sigue siendo un partido programado válido.
        assertEquals(Status.SCHEDULED, m.get(2).status());
        assertEquals(LocalTime.of(21, 0), m.get(2).time());
        assertEquals(LocalDate.of(2025, 7, 19), m.get(2).date());
    }

    @Test
    void wikipediaPartidoRebuilds90MinuteScoreAndStage() {
        String wiki = """
                == Liguilla ==
                === Cuartos de final ===
                ==== Guadalajara – Pachuca ====
                {{Partido
                | fecha                      = {{fecha|26|11|2026}}
                | hora                       = 19:00 ([[UTC-06:00|UTC-6]])
                | local                      = [[Club de Fútbol Pachuca|Pachuca]]
                | resultado                  = 2:1''' (0:1)
                | visita                     = '''[[Club Deportivo Guadalajara (México)|Guadalajara]]'''
                | goleslocal                 = [[Oussama Idrissi|Idrissi]] {{gol|48||90+2}}
                | asistencia                 =
                }}
                === Semifinales ===
                {{Partido
                | fecha       = {{fecha|3|12|2026}}
                | hora        = 21:00
                | local       = [[Club de Fútbol Monterrey|Monterrey]]
                | resultado   =
                | visita      = [[Club Deportivo Guadalajara (México)|Guadalajara]]
                }}
                {{Partido
                | fecha       = {{fecha||12|2026}}
                | local       =
                | visita      =
                }}
                === Final ===
                ==== Final - Vuelta ====
                {{Partido
                | fecha       = {{fecha|17|12|2026}}
                | local       = [[Club América|América]]
                | resultado   = 3:1 {{sin negrita|(1:1; 0:0)}}
                | visita      = [[Tigres de la UANL|Tigres UANL]]
                | goleslocal  = [[A|A]] {{gol|90+4|pen.}}<br>[[B|B]] {{gol|104||120}}
                | golesvisita = [[C|C]] {{gol|5|a.g.}}
                | prórroga    = sí
                }}
                """;
        var m = new WikipediaParser(teams).parse(wiki, "2026-A");
        assertEquals(3, m.size(), "la plantilla vacía se ignora");
        assertEquals(Stage.QUARTERFINAL, m.get(0).stage());
        assertEquals("2-1", m.get(0).score());
        assertFalse(m.get(0).extraTime());
        assertEquals(Stage.SEMIFINAL, m.get(1).stage());
        assertEquals(Status.SCHEDULED, m.get(1).status());
        assertEquals(Stage.FINAL, m.get(2).stage());
        assertTrue(m.get(2).extraTime());
        assertEquals("1-1", m.get(2).score());
    }

    @Test
    void incompleteGoalListDoesNotInventA90MinuteScore() {
        assertNull(PartidoTemplateParser.goalsIn90("{{gol|91}}", 3));
        assertEquals(0, PartidoTemplateParser.goalsIn90("{{gol|91}} {{gol|104}} {{gol|120}}", 3));
        assertEquals(0, PartidoTemplateParser.goalsIn90("", 0));
    }
}
