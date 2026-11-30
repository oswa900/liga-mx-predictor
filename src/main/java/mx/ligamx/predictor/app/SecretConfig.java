package mx.ligamx.predictor.app;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/** Clave de The Odds API. No implementa toString con el valor, para que no termine en un registro. */
public final class SecretConfig {
    private static final String NAME = "THE_ODDS_API_KEY";

    private SecretConfig() {}

    /** La variable de entorno tiene prioridad sobre config/local.properties. */
    public static Optional<String> oddsApiKey(Path configDir) throws IOException {
        String env = System.getenv(NAME);
        if (env != null && !env.isBlank()) return Optional.of(env.strip());
        Path file = configDir.resolve("local.properties");
        if (!Files.exists(file)) return Optional.empty();
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        String v = p.getProperty(NAME, "").strip();
        return v.isEmpty() ? Optional.empty() : Optional.of(v);
    }
}
