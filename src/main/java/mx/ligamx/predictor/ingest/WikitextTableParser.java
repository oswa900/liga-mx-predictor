package mx.ligamx.predictor.ingest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Convierte tablas de wikitexto en filas, repitiendo las celdas con rowspan y colspan. */
public final class WikitextTableParser {
    public record Cell(String text, boolean header) {}

    private static final Pattern SPAN =
            Pattern.compile("(rowspan|colspan)\\s*=\\s*[\"']?\\s*(\\d+)", Pattern.CASE_INSENSITIVE);

    private WikitextTableParser() {}

    public static List<List<List<Cell>>> tables(String wikitext) {
        List<List<List<Cell>>> out = new ArrayList<>();
        // Una tabla anidada se procesa aparte y no se mezcla con la exterior.
        List<List<String>> stack = new ArrayList<>();
        for (String line : wikitext.split("\\R")) {
            String s = line.strip();
            if (s.startsWith("{|")) {
                stack.add(new ArrayList<>());
            } else if (s.startsWith("|}") && !s.startsWith("|}}")) {
                if (!stack.isEmpty()) out.add(grid(stack.remove(stack.size() - 1)));
            } else if (!stack.isEmpty()) {
                stack.get(stack.size() - 1).add(line);
            }
        }
        // Tablas sin cierre: se aprovecha lo que haya.
        while (!stack.isEmpty()) out.add(grid(stack.remove(stack.size() - 1)));
        return out;
    }

    private record Raw(String text, boolean header, int rowspan, int colspan) {}

    private static List<List<Cell>> grid(List<String> lines) {
        List<List<Raw>> rows = new ArrayList<>();
        List<Raw> row = new ArrayList<>();
        StringBuilder cell = null;
        boolean header = false;
        for (String line : lines) {
            String s = line.strip();
            boolean newRow = s.startsWith("|-");
            boolean caption = s.startsWith("|+");
            boolean newCell = !newRow && !caption && (s.startsWith("|") || s.startsWith("!"));
            if (newRow || caption || newCell) {
                if (cell != null) addCells(row, cell.toString(), header);
                cell = null;
            }
            if (newRow) {
                if (!row.isEmpty()) rows.add(row);
                row = new ArrayList<>();
            } else if (newCell) {
                header = s.startsWith("!");
                cell = new StringBuilder(s.substring(1));
            } else if (!caption && cell != null) {
                cell.append('\n').append(line);
            }
        }
        if (cell != null) addCells(row, cell.toString(), header);
        if (!row.isEmpty()) rows.add(row);
        return expand(rows);
    }

    private static void addCells(List<Raw> row, String content, boolean header) {
        for (String part : splitTop(content, header)) {
            int bar = topLevelBar(part);
            String attrs = "";
            String text = part;
            if (bar >= 0 && part.substring(0, bar).contains("=") && !part.substring(0, bar).contains("[")) {
                attrs = part.substring(0, bar);
                text = part.substring(bar + 1);
            }
            int rs = 1;
            int cs = 1;
            Matcher m = SPAN.matcher(attrs);
            while (m.find()) {
                int n = Math.max(1, Math.min(60, Integer.parseInt(m.group(2))));
                if (m.group(1).equalsIgnoreCase("rowspan")) rs = n; else cs = n;
            }
            row.add(new Raw(text.strip(), header, rs, cs));
        }
    }

    /** Separa celdas en la misma línea (|| o !!), sin cortar enlaces ni plantillas. */
    private static List<String> splitTop(String s, boolean header) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length() - 1; i++) {
            String two = s.substring(i, i + 2);
            if (two.equals("[[") || two.equals("{{")) { depth++; i++; }
            else if (two.equals("]]") || two.equals("}}")) { depth = Math.max(0, depth - 1); i++; }
            else if (depth == 0 && (two.equals("||") || (header && two.equals("!!")))) {
                out.add(s.substring(start, i));
                start = i + 2;
                i++;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static int topLevelBar(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if ((c == '[' && n == '[') || (c == '{' && n == '{')) { depth++; i++; }
            else if ((c == ']' && n == ']') || (c == '}' && n == '}')) { depth = Math.max(0, depth - 1); i++; }
            else if (c == '|' && depth == 0) return i;
        }
        return -1;
    }

    private static List<List<Cell>> expand(List<List<Raw>> rows) {
        List<List<Cell>> out = new ArrayList<>();
        Map<Integer, Cell> carry = new HashMap<>();
        Map<Integer, Integer> left = new HashMap<>();
        for (List<Raw> raw : rows) {
            List<Cell> line = new ArrayList<>();
            int next = 0;
            while (next < raw.size() || left.getOrDefault(line.size(), 0) > 0) {
                int col = line.size();
                if (left.getOrDefault(col, 0) > 0) {
                    line.add(carry.get(col));
                    left.merge(col, -1, Integer::sum);
                    continue;
                }
                Raw r = raw.get(next++);
                Cell c = new Cell(r.text(), r.header());
                for (int k = 0; k < r.colspan(); k++) {
                    int at = line.size();
                    line.add(c);
                    carry.put(at, c);
                    left.put(at, r.rowspan() - 1);
                }
            }
            out.add(line);
        }
        return out;
    }
}
