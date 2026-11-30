package mx.ligamx.predictor.ingest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extrae las plantillas {{Partido}} (liguilla), con el título de la sección donde aparecen. */
public final class PartidoTemplateParser {
    /** @param headings títulos de sección vigentes, del más general al más específico */
    public record Partido(Map<String, String> params, List<String> headings) {
        public String get(String key) { return params.getOrDefault(key, ""); }
    }

    private static final Pattern START = Pattern.compile("\\{\\{\\s*[Pp]artido\\s*(?=[|\\n])");
    private static final Pattern HEADING = Pattern.compile("(?m)^(={2,6})\\s*(.+?)\\s*\\1\\s*$");
    private static final Pattern GOAL = Pattern.compile("\\{\\{\\s*[Gg]ol\\s*\\|([^{}]*)}}");
    private static final Pattern MINUTE = Pattern.compile("^\\s*(\\d{1,3})(?:\\s*\\+\\s*\\d+)?\\s*'?\\s*$");

    private PartidoTemplateParser() {}

    public static List<Partido> parse(String text) {
        List<Partido> out = new ArrayList<>();
        Matcher m = START.matcher(text);
        while (m.find()) {
            int end = closing(text, m.start());
            if (end < 0) continue;
            out.add(new Partido(params(text.substring(m.end(), end)), headings(text, m.start())));
        }
        return out;
    }

    private static int closing(String s, int start) {
        int depth = 0;
        for (int i = start; i < s.length() - 1; i++) {
            if (s.startsWith("{{", i)) { depth++; i++; }
            else if (s.startsWith("}}", i)) {
                depth--;
                if (depth == 0) return i;
                i++;
            }
        }
        return -1;
    }

    private static Map<String, String> params(String body) {
        Map<String, String> out = new HashMap<>();
        int depth = 0;
        int start = -1;
        for (int i = 0; i <= body.length(); i++) {
            boolean end = i == body.length();
            if (!end && (body.startsWith("{{", i) || body.startsWith("[[", i))) { depth++; i++; continue; }
            if (!end && (body.startsWith("}}", i) || body.startsWith("]]", i))) {
                depth = Math.max(0, depth - 1);
                i++;
                continue;
            }
            if (end || (depth == 0 && body.charAt(i) == '|')) {
                if (start >= 0) {
                    String p = body.substring(start, i);
                    int eq = p.indexOf('=');
                    if (eq > 0) out.put(p.substring(0, eq).strip().toLowerCase(Locale.ROOT), p.substring(eq + 1).strip());
                }
                start = i + 1;
            }
        }
        return out;
    }

    private static List<String> headings(String text, int pos) {
        String[] levels = new String[7];
        Matcher m = HEADING.matcher(text).region(0, pos);
        while (m.find()) {
            int lvl = m.group(1).length();
            levels[lvl] = m.group(2);
            for (int k = lvl + 1; k < levels.length; k++) levels[k] = null;
        }
        List<String> out = new ArrayList<>();
        for (String l : levels) if (l != null) out.add(l);
        return out;
    }

    /**
     * Cuenta los goles hasta el 90' (incluye 90+X). Devuelve null si el número total de goles
     * no coincide con el marcador final, porque entonces la lista está incompleta.
     */
    public static Integer goalsIn90(String goals, int finalGoals) {
        int total = 0;
        int in90 = 0;
        Matcher g = GOAL.matcher(goals);
        while (g.find()) {
            for (String arg : g.group(1).split("\\|")) {
                Matcher min = MINUTE.matcher(arg);
                if (!min.matches()) continue;
                total++;
                if (Integer.parseInt(min.group(1)) <= 90) in90++;
            }
        }
        return total == finalGoals ? in90 : null;
    }
}
