package mx.ligamx.predictor.automation;

import java.util.List;
import mx.ligamx.predictor.app.ModelStore;
import mx.ligamx.predictor.domain.Match;

/** Decide si hay que reentrenar. */
public final class RetrainPolicy {
    public static final int MIN_NEW_MATCHES = 9;

    /** @param reason explicación para el usuario */
    public record Decision(boolean retrain, String reason) {}

    private RetrainPolicy() {}

    public static Decision decide(List<Match> matches, ModelStore.Meta meta) {
        if (meta == null) return new Decision(true, "Todavía no había un modelo");
        if (!ModelStore.trainingSha(matches, meta.dataEnd()).equals(meta.trainingSha())) {
            return new Decision(true, "Cambió un partido que ya se había usado");
        }
        long fresh = matches.stream().filter(m -> m.date().isAfter(meta.dataEnd())).count();
        return fresh >= MIN_NEW_MATCHES
                ? new Decision(true, "Hay " + fresh + " partidos nuevos")
                : new Decision(false, "Hay " + fresh + " de los " + MIN_NEW_MATCHES + " partidos nuevos necesarios");
    }
}
