package centrala;

/**
 * Stan pojedynczego czujnika widziany z perspektywy centrali.
 */
public enum SensorStatus {
    OK("OK"),
    ALARM("ALARM"),
    BRAK_LACZNOSCI("BRAK ŁĄCZNOŚCI");

    private String label;

    SensorStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    @Override
    public String toString() {
        return label;
    }
}
