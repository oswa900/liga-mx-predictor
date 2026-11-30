package mx.ligamx.predictor.domain;

public enum Stage {
    REGULAR, PLAYIN, QUARTERFINAL, SEMIFINAL, FINAL, UNKNOWN;

    /** Fases a ida y vuelta. */
    public boolean twoLegged() { return this == QUARTERFINAL || this == SEMIFINAL || this == FINAL; }

    public boolean playoff() { return this == PLAYIN || twoLegged(); }
}
