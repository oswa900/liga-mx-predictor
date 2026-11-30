package mx.ligamx.predictor.ingest;

import java.io.IOException;
import java.io.StringReader;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import mx.ligamx.predictor.clean.KickoffNormalizer;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;

/** Lee los CSV de football-data: historial (A) y próximos partidos (D). */
public class FootballDataParser {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final TeamResolver teams;

    public FootballDataParser(TeamResolver teams) { this.teams = teams; }

    /** Fila que no se pudo leer; cuenta como rechazada para que el total siempre cuadre. */
    public record BadRow(String text, String reason) {}

    public record Result(List<RawMatch> matches, List<BadRow> bad) {}

    public record Fixture(Instant kickoff, String home, String away, Odds average) {}

    public Result parseResults(String csv) throws IOException {
        List<RawMatch> out = new ArrayList<>();
        List<BadRow> bad = new ArrayList<>();
        for (CSVRecord r : records(csv)) {
            String raw = get(r, "Date") + " " + get(r, "Home") + " - " + get(r, "Away");
            try {
                LocalDate ukDate = LocalDate.parse(get(r, "Date"), DATE);
                Instant kickoff = KickoffNormalizer.fromUk(ukDate, time(get(r, "Time")));
                LocalDate date = KickoffNormalizer.mexicoDate(kickoff);
                String home = teams.resolve(get(r, "Home"), date);
                String away = teams.resolve(get(r, "Away"), date);
                if (home == null || away == null) {
                    bad.add(new BadRow(raw, "UNKNOWN_TEAM"));
                    continue;
                }
                int hg = Integer.parseInt(get(r, "HG"));
                int ag = Integer.parseInt(get(r, "AG"));
                String res = hg > ag ? "H" : hg < ag ? "A" : "D";
                if (!res.equals(get(r, "Res"))) {
                    bad.add(new BadRow(raw, "INCONSISTENT_RESULT"));
                    continue;
                }
                int firstYear = Integer.parseInt(get(r, "Season").substring(0, 4));
                String tournament = date.getYear() <= firstYear ? firstYear + "-A" : (firstYear + 1) + "-C";
                out.add(new RawMatch(Source.A, tournament, date, null, kickoff, home, away, hg, ag,
                        RawMatch.Status.PLAYED, false, Stage.UNKNOWN, null, null, null, null,
                        Odds.of(num(r, "AvgCH"), num(r, "AvgCD"), num(r, "AvgCA"))));
            } catch (DateTimeException | NumberFormatException | StringIndexOutOfBoundsException e) {
                bad.add(new BadRow(raw, "UNREADABLE"));
            }
        }
        return new Result(out, bad);
    }

    public List<Fixture> parseFixtures(String csv) throws IOException {
        List<Fixture> out = new ArrayList<>();
        for (CSVRecord r : records(csv)) {
            if (!"Mexico".equals(get(r, "Country"))) continue;
            try {
                Instant kickoff = KickoffNormalizer.fromUk(LocalDate.parse(get(r, "Date"), DATE), time(get(r, "Time")));
                LocalDate date = KickoffNormalizer.mexicoDate(kickoff);
                String home = teams.resolve(get(r, "Home"), date);
                String away = teams.resolve(get(r, "Away"), date);
                if (home != null && away != null) {
                    out.add(new Fixture(kickoff, home, away, Odds.of(num(r, "AvgH"), num(r, "AvgD"), num(r, "AvgA"))));
                }
            } catch (DateTimeException e) {
                // Sin fecha u hora válidas no se puede saber qué día se juega.
            }
        }
        return out;
    }

    private static Iterable<CSVRecord> records(String csv) throws IOException {
        String text = csv.startsWith("﻿") ? csv.substring(1) : csv;
        // El encabezado de A termina con columnas vacías repetidas.
        return CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true)
                .setAllowMissingColumnNames(true).setTrim(true).get().parse(new StringReader(text));
    }

    /** Algunas horas vienen con apóstrofo (' 01:00'). */
    private static LocalTime time(String s) { return LocalTime.parse(s.replace("'", "").strip()); }

    private static String get(CSVRecord r, String col) { return r.isSet(col) ? r.get(col) : ""; }

    private static Double num(CSVRecord r, String col) {
        String s = get(r, col);
        try {
            return s.isEmpty() ? null : Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
