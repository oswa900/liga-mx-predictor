package mx.ligamx.predictor.evaluation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import mx.ligamx.predictor.model.DixonColesModel;
import mx.ligamx.predictor.model.ModelSpec;
import mx.ligamx.predictor.picks.Market;
import mx.ligamx.predictor.picks.PickRules;

/**
 * Configuración fijada en validación. La prueba y producción la usan sin cambiarla.
 *
 * @param chosen        nombre del algoritmo elegido, o "ENSEMBLE"
 * @param temperatures  temperatura por candidato
 * @param marketCoef    combinación con cuotas {modelo, mercado}
 * @param useMarket     true si la versión con cuotas mejoró lo suficiente en validación
 * @param valueMargin   reducción de la probabilidad al calcular el valor
 */
public record Selection(Instant createdAt, String dataSha256, LocalDate dataEnd, List<String> validation,
                        List<String> test, DixonColesModel.Config dixonColes, List<ModelSpec> members,
                        double[] weights, Map<String, Double> temperatures, String chosen, double[] marketCoef,
                        boolean useMarket, Map<Market, Double> baseRates,
                        Map<Market.Family, PickRules.FamilyRule> rules, double valueMargin) {
    public static final String ENSEMBLE = "ENSEMBLE";
}
