package mx.ligamx.predictor.ingest;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mx.ligamx.predictor.clean.TeamResolver;
import mx.ligamx.predictor.domain.RawMatch;
import mx.ligamx.predictor.domain.Source;
import mx.ligamx.predictor.domain.Stage;

/** Lee los artículos de torneo de Wikipedia (B): tablas por jornada y plantillas de liguilla. */
public class WikipediaParser {
    private static final Pattern REF = Pattern.compile("<ref[^>]*/>|<ref[^>]*>.*?</ref>|<!--.*?-->", Pattern.DOTALL);
    private static final Pattern URL = Pattern.compile("https?://[^\\s'\\]]+");
    private static final Pattern LINK = Pattern.compile("\\[\\[([^\\]|#]+)[^\\]]*]]");
    private static final Pattern SCORE = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*[-–—:]\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern TEXT_DATE =
            Pattern.compile("(\\d{1,2})\\.?[ºo°]?\\s+de\\s+([a-z]+)(?:\\s+(?:de|del)\\s+(\\d{4}))?");
    private static final Pattern TEMPLATE_DATE =
            Pattern.compile("\\{\\{\\s*[Ff]echa\\s*\\|\\s*(\\d{1,2})\\s*\\|\\s*(\\d{1,2})\\s*\\|\\s*(\\d{4})");
    private static final Pattern TIME = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Pattern MATCHDAY = Pattern.compile("Jornada\\s+(\\d{1,2})");
    private static final List<String> MONTHS = List.of("enero", "febrero", "marzo", "abril", "mayo", "junio",
            "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre");

    private final TeamResolver teams;

    public WikipediaParser(TeamResolver teams) { this.teams = teams; }

    /** @param tournament clave del torneo, por ejemplo 2023-A */
    public List<RawMatch> parse(String wikitext, String tournament) {
        String text = REF.matcher(wikitext).replaceAll("");
        int year = Integer.parseInt(tournament.substring(0, 4));
        List<RawMatch> out = new ArrayList<>();
        for (var table : WikitextTableParser.tables(text)) regular(table, tournament, year, out);
        for (var p : PartidoTemplateParser.parse(text)) playoff(p, tournament, year, out);
        return out;
    }

    private void regular(List<List<WikitextTableParser.Cell>> table, String tournament, int year, List<RawMatch> out) {
        Integer matchday = null;
        Map<String, Integer> cols = null;
        for (var row : table) {
            if (row.isEmpty()) continue;
            boolean header = row.stream().allMatch(WikitextTableParser.Cell::header);
            if (header) {
                Matcher j = MATCHDAY.matcher(row.get(0).text());
                if (j.find()) matchday = Integer.valueOf(j.group(1));
                Map<String, Integer> found = new HashMap<>();
                for (int i = 0; i < row.size(); i++) {
                    found.putIfAbsent(plain(row.get(i).text()).toLowerCase(Locale.ROOT), i);
                }
                if (found.containsKey("local") && found.containsKey("visitante")) cols = found;
                continue;
            }
            if (cols == null || matchday == null) continue;
            String homeLink = link(cell(row, cols, "local"));
            String awayLink = link(cell(row, cols, "visitante"));
            LocalDate date = date(cell(row, cols, "fecha"), year);
            if (homeLink == null || awayLink == null || date == null) continue;
            String home = teams.resolve(homeLink, date);
            String away = teams.resolve(awayLink, date);
            if (home == null || away == null) continue;
            int[] s = score(cell(row, cols, "resultado"));
            out.add(new RawMatch(Source.B, tournament, date, time(cell(row, cols, "hora")), null, home, away,
                    s == null ? null : s[0], s == null ? null : s[1],
                    s == null ? RawMatch.Status.SCHEDULED : RawMatch.Status.PLAYED, false, Stage.REGULAR, matchday,
                    number(cell(row, cols, "espectadores")), number(cell(row, cols, "{{ama}}")),
                    number(cell(row, cols, "{{expulsado}}")), null));
        }
    }

    private void playoff(PartidoTemplateParser.Partido p, String tournament, int year, List<RawMatch> out) {
        Stage stage = stage(p.headings());
        String homeLink = link(p.get("local"));
        String awayLink = link(p.get("visita"));
        LocalDate date = date(p.get("fecha"), year);
        if (homeLink == null || awayLink == null || date == null) return;
        String home = teams.resolve(homeLink, date);
        String away = teams.resolve(awayLink, date);
        if (home == null || away == null) return;
        int[] s = score(p.get("resultado"));
        boolean et = plain(p.get("prórroga")).toLowerCase(Locale.ROOT).startsWith("s");
        Integer hg = s == null ? null : (Integer) s[0];
        Integer ag = s == null ? null : (Integer) s[1];
        if (s != null && et) {
            // El resultado publicado incluye la prórroga: se reconstruye a 90' con los minutos de los goles.
            hg = PartidoTemplateParser.goalsIn90(p.get("goleslocal"), s[0]);
            ag = PartidoTemplateParser.goalsIn90(p.get("golesvisita"), s[1]);
            if (hg == null || ag == null) {
                hg = null;
                ag = null;
            }
        }
        out.add(new RawMatch(Source.B, tournament, date, time(p.get("hora")), null, home, away, hg, ag,
                s == null ? RawMatch.Status.SCHEDULED : RawMatch.Status.PLAYED, et, stage, null,
                number(p.get("asistencia")), null, null, null));
    }

    /** La sección más específica manda: "Final - Ida" dentro de "Liguilla" es FINAL. */
    static Stage stage(List<String> headings) {
        for (int i = headings.size() - 1; i >= 0; i--) {
            String h = strip(headings.get(i));
            if (h.contains("cuartos")) return Stage.QUARTERFINAL;
            if (h.contains("semifinal")) return Stage.SEMIFINAL;
            if (h.contains("reclasific") || h.contains("repechaje") || h.contains("play-in") || h.contains("play in")) {
                return Stage.PLAYIN;
            }
            if (h.startsWith("final")) return Stage.FINAL;
        }
        return Stage.UNKNOWN;
    }

    private static String cell(List<WikitextTableParser.Cell> row, Map<String, Integer> cols, String name) {
        Integer i = cols.get(name);
        return i == null || i >= row.size() ? "" : row.get(i).text();
    }

    private static String link(String s) {
        Matcher m = LINK.matcher(s);
        return m.find() ? m.group(1).replace('_', ' ').strip() : null;
    }

    static int[] score(String s) {
        String clean = URL.matcher(s).replaceAll(" ").replaceAll("\\{\\{[^{}]*}}", " ").replace("'", " ");
        Matcher m = SCORE.matcher(clean);
        return m.find() ? new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : null;
    }

    static LocalDate date(String s, int year) {
        try {
            Matcher t = TEMPLATE_DATE.matcher(s);
            if (t.find()) {
                return LocalDate.of(Integer.parseInt(t.group(3)), Integer.parseInt(t.group(2)),
                        Integer.parseInt(t.group(1)));
            }
            Matcher m = TEXT_DATE.matcher(strip(s));
            if (!m.find()) return null;
            int month = MONTHS.indexOf(m.group(2)) + 1;
            if (month == 0) return null;
            int y = m.group(3) != null ? Integer.parseInt(m.group(3)) : year;
            return LocalDate.of(y, month, Integer.parseInt(m.group(1)));
        } catch (DateTimeException e) {
            return null;
        }
    }

    static LocalTime time(String s) {
        Matcher m = TIME.matcher(s);
        if (!m.find()) return null;
        int h = Integer.parseInt(m.group(1));
        int min = Integer.parseInt(m.group(2));
        return h < 24 && min < 60 ? LocalTime.of(h, min) : null;
    }

    /** "28{{esd}}893" o "15 080" → número. Devuelve null si hay texto ("A puerta cerrada"). */
    static Integer number(String s) {
        String d = s.replaceAll("\\{\\{\\s*esd\\s*}}|&nbsp;|[\\s\\u00a0\\u202f.,']", "");
        return d.matches("\\d{1,6}") ? Integer.valueOf(d) : null;
    }

    /** Quita formato, pero conserva plantillas como {{ama}}, que identifican columnas. */
    private static String plain(String s) {
        return s.replace("'''", "").replace("''", "").replace(' ', ' ').strip();
    }

    private static String strip(String s) {
        return Normalizer.normalize(plain(s), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }
}
