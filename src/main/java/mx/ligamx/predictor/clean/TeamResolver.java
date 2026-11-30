package mx.ligamx.predictor.clean;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;

/**
 * Identifica equipos por nombre exacto (sin distinguir mayúsculas ni acentos). Nunca adivina por parecido.
 * Un alias puede tener fechas de validez, porque algunas fuentes reutilizan un nombre para otra franquicia.
 */
public class TeamResolver {
    /** @param color1 color principal (#rrggbb); color2, secundario. Solo se usan en la web. */
    public record Team(String id, String name, ZoneId zone, String abbr, String color1, String color2) {}

    private record Alias(String team, LocalDate from, LocalDate to) {
        boolean covers(LocalDate d) {
            return (from == null || !d.isBefore(from)) && (to == null || !d.isAfter(to));
        }
    }

    private final Map<String, Team> teams = new LinkedHashMap<>();
    private final Map<String, List<Alias>> aliases = new HashMap<>();
    private final TreeMap<String, Integer> unknown = new TreeMap<>();

    public TeamResolver(Path configDir) throws IOException {
        CSVFormat csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
        try (Reader r = Files.newBufferedReader(configDir.resolve("teams.csv"), StandardCharsets.UTF_8)) {
            for (CSVRecord c : csv.parse(r)) {
                Team t = new Team(c.get("id"), c.get("name"), ZoneId.of(c.get("zone")), c.get("abbr"),
                        c.get("color1"), c.get("color2"));
                teams.put(t.id(), t);
            }
        }
        try (Reader r = Files.newBufferedReader(configDir.resolve("team_aliases.csv"), StandardCharsets.UTF_8)) {
            for (CSVRecord c : csv.parse(r)) {
                if (!teams.containsKey(c.get("team"))) throw new IOException("Alias sin equipo: " + c.get("alias"));
                aliases.computeIfAbsent(key(c.get("alias")), k -> new ArrayList<>())
                        .add(new Alias(c.get("team"), date(c.get("from")), date(c.get("to"))));
            }
        }
        // El nombre oficial también sirve, salvo que tenga alias con fechas.
        for (Team t : teams.values()) {
            aliases.computeIfAbsent(key(t.name()), k -> List.of(new Alias(t.id(), null, null)));
        }
    }

    /** Devuelve null y registra el nombre si no se reconoce para esa fecha. */
    public synchronized String resolve(String name, LocalDate date) {
        for (Alias a : aliases.getOrDefault(key(name), List.of())) {
            if (a.covers(date)) return a.team();
        }
        unknown.merge(name.strip(), 1, Integer::sum);
        return null;
    }

    public Team team(String id) {
        Team t = teams.get(id);
        if (t == null) throw new IllegalArgumentException("Equipo desconocido: " + id);
        return t;
    }

    public boolean exists(String id) { return teams.containsKey(id); }

    public Collection<Team> all() { return teams.values(); }

    public synchronized Map<String, Integer> unknownNames() { return new TreeMap<>(unknown); }

    private static LocalDate date(String s) { return s == null || s.isBlank() ? null : LocalDate.parse(s); }

    static String key(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .replace(' ', ' ').strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
