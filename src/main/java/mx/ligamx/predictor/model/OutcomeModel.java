package mx.ligamx.predictor.model;

import mx.ligamx.predictor.features.FeatureBuilder;

/** Modelo 1X2. */
public interface OutcomeModel {
    /** {local, empate, visitante}; siempre positivas y suman 1. */
    double[] predict(FeatureBuilder.Row row);
}
