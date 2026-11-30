package mx.ligamx.predictor.ingest;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;

/** Lee el formato de texto de openfootball (E). */
public class FootballTxtParser {
    private static final Pattern DATE =
            Pattern.compile("^\\s+(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) ([A-Z][a-z]{2}) (\\d{1,2})(?: (\\d{4}))?\\s*$");
    private static final Pattern MATCH =
            Pattern.compile("^\\s+(?:(\\d{1,2})[:.](\\d{2})\\s+)?(\\S.*?)\\s+v\\s+(\\S.*?)\\s{2,}(\\S.*?)\\s*$");
    private static final Pattern SCORE = Pattern.compile("(\\d+)-(\\d+)");
    private static final List<String> MONTHS =
            List.of("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec");
    private static final Map<String, Stage> STAGES = Map.of("Quarterfinals", Stage.QUARTERFINAL,
            "Semifinals", Stage.SEMIFINAL, "Final", Stage.FINAL);

    private final TeamResolver teams;

    public FootballTxtParser(TeamResolver teams) { this.teams = teams; }

    /** @param firstYear primer año de la temporada: 2023 para 2023-24 */
    public List<RawMatch> parse(String text, int firstYear) {
        List<RawMatch> out = new ArrayList<>();
        String tournament = null;
        Stage stage = Stage.UNKNOWN;
        Integer matchday = null;
        LocalDate date = null;
        LocalTime time = null;
        for (String line : text.split("\\R")) {
            if (line.isBlank() || line.startsWith("#") || line.startsWith("=")) continue;
            if (line.startsWith("▪")) {
                String h = line.substring(1).strip();
                boolean apertura = h.startsWith("Apertura");
                tournament = apertura ? firstYear + "-A" : (firstYear + 1) + "-C";
                String part = h.substring(h.indexOf(',') + 1).strip();
                matchday = part.startsWith("Matchday ") ? Integer.valueOf(part.substring(9).strip()) : null;
                stage = matchday != null ? Stage.REGULAR : STAGES.getOrDefault(part, Stage.PLAYIN);
                time = null;
                continue;
            }
            Matcher d = DATE.matcher(line);
            if (d.matches()) {
                int month = MONTHS.indexOf(d.group(1)) + 1;
                // Sin año explícito, se deduce del torneo: Apertura usa el primer año y Clausura el segundo.
                int year = d.group(3) != null ? Integer.parseInt(d.group(3))
                        : tournament != null && tournament.endsWith("-C") ? firstYear + 1 : firstYear;
                try {
                    date = LocalDate.of(year, month, Integer.parseInt(d.group(2)));
                } catch (DateTimeException e) {
                    date = null;
                }
                time = null;
                continue;
            }
            Matcher m = MATCH.matcher(line);
            if (!m.matches() || date == null || tournament == null) continue;
            if (m.group(1) != null) time = LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            String home = teams.resolve(m.group(3), date);
            String away = teams.resolve(m.group(4), date);
            if (home == null || away == null) continue;
            Score s = score(m.group(5));
            out.add(new RawMatch(Source.E, tournament, date, time, null, home, away, s.home, s.away, s.status,
                    s.extraTime, stage, matchday, null, null, null, null));
        }
        return out;
    }

    record Score(Integer home, Integer away, RawMatch.Status status, boolean extraTime) {}

    /**
     * Con prórroga o penales, el primer marcador entre paréntesis es el de 90 minutos:
     * "4-2 pen. 2-1 a.e.t. (2-1, 0-1)" y "3-0 a.e.t. (0-0)". En un partido normal, el paréntesis es el medio tiempo.
     */
    static Score score(String s) {
        if (s.contains("[cancelled]")) return new Score(null, null, RawMatch.Status.CANCELLED, false);
        if (s.contains("[awarded]")) return new Score(null, null, RawMatch.Status.AWARDED, false);
        if (s.contains("[")) return new Score(null, null, RawMatch.Status.CANCELLED, false);
        boolean et = s.contains("a.e.t.");
        boolean special = et || s.contains("pen.");
        int from = special ? s.indexOf('(') : 0;
        if (from < 0) return new Score(null, null, RawMatch.Status.PLAYED, et);
        Matcher m = SCORE.matcher(s.substring(from));
        if (!m.find()) return new Score(null, null, RawMatch.Status.SCHEDULED, et);
        return new Score(Integer.valueOf(m.group(1)), Integer.valueOf(m.group(2)), RawMatch.Status.PLAYED, et);
    }
}
