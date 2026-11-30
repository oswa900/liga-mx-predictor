package mx.ligamx.predictor.clean;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import mx.ligamx.predictor.domain.Match;
import mx.ligamx.predictor.domain.Odds;
import mx.ligamx.predictor.domain.Stage;
import mx.ligamx.predictor.util.Files2;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

/** Lectura y escritura de los CSV procesados. El resultado es determinista para los mismos datos. */
public final class MatchCsv {
    private static final String[] HEADER = {"tournament", "date", "kickoff_utc", "home", "away", "home_goals",
        "away_goals", "stage", "matchday", "leg", "confidence", "sources", "flags", "attendance", "yellows", "reds",
        "odds_home", "odds_draw", "odds_away"};

    private MatchCsv() {}

    public static void write(Path file, List<Match> matches) throws IOException {
        List<Object[]> rows = new ArrayList<>();
        for (Match m : matches) {
            Odds o = m.odds();
            rows.add(new Object[] {m.tournament(), m.date(), m.kickoff(), m.home(), m.away(), m.homeGoals(),
                m.awayGoals(), m.stage(), m.matchday(), m.leg(), m.confidence(), m.sources(), m.flags(),
                m.attendance(), m.yellows(), m.reds(),
                o == null ? null : o.home(), o == null ? null : o.draw(), o == null ? null : o.away()});
        }
        writeRows(file, HEADER, rows);
    }

    public static void writeRows(Path file, String[] header, List<Object[]> rows) throws IOException {
        StringWriter sw = new StringWriter();
        CSVFormat fmt = CSVFormat.DEFAULT.builder().setHeader(header).setRecordSeparator("\n").get();
        try (CSVPrinter p = new CSVPrinter(sw, fmt)) {
            for (Object[] r : rows) p.printRecord(r);
        }
        Files2.writeAtomic(file, sw.toString());
    }

    public static List<Match> read(Path file) throws IOException {
        List<Match> out = new ArrayList<>();
        CSVFormat fmt = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (CSVRecord c : fmt.parse(r)) {
                out.add(new Match(c.get("tournament"), LocalDate.parse(c.get("date")),
                        c.get("kickoff_utc").isEmpty() ? null : Instant.parse(c.get("kickoff_utc")),
                        c.get("home"), c.get("away"),
                        Integer.parseInt(c.get("home_goals")), Integer.parseInt(c.get("away_goals")),
                        Stage.valueOf(c.get("stage")), integer(c.get("matchday")), Integer.parseInt(c.get("leg")),
                        Match.Confidence.valueOf(c.get("confidence")), c.get("sources"), c.get("flags"),
                        integer(c.get("attendance")), integer(c.get("yellows")), integer(c.get("reds")),
                        Odds.of(dbl(c.get("odds_home")), dbl(c.get("odds_draw")), dbl(c.get("odds_away")))));
            }
        }
        return out;
    }

    private static Integer integer(String s) { return s.isEmpty() ? null : Integer.valueOf(s); }

    private static Double dbl(String s) { return s.isEmpty() ? null : Double.valueOf(s); }
}
