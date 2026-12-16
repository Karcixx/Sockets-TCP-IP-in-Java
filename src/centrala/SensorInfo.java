package centrala;

/**
 * Bezpieczna wątkowo reprezentacja zarejestrowanego czujnika przechowywana przez centralę.
 * Centrala NIE przechowuje obiektu gniazda ani wątku czujnika – jedynie jego metadane sieciowe i stan.
 */
public class SensorInfo {
    private String id;
    private String strefa;
    private String host;
    private int port;
    private long lastHeartbeatMillis;
    private SensorStatus status;
    private boolean disconnectAlarmRaised;

    public SensorInfo(String id, String strefa, String host, int port, long nowMillis) {
        this.id = id;
        this.strefa = strefa;
        this.host = host;
        this.port = port;
        this.lastHeartbeatMillis = nowMillis;
        this.status = SensorStatus.OK;
        this.disconnectAlarmRaised = false;
    }

    public synchronized String getId() {
        return id;
    }

    public synchronized String getStrefa() {
        return strefa;
    }

    public synchronized String getHost() {
        return host;
    }

    public synchronized int getPort() {
        return port;
    }

    public synchronized long getLastHeartbeatMillis() {
        return lastHeartbeatMillis;
    }

    public synchronized SensorStatus getStatus() {
        return status;
    }

    /**
     * Aktualizuje dane przy ponownej rejestracji czujnika o tym samym identyfikatorze,
     * o ile poprzedni czujnik utracił łączność ({@link SensorStatus#BRAK_LACZNOSCI}).
     * Jeśli czujnik o tym identyfikatorze nadal działa, nie modyfikuje jego danych i zwraca false.
     *
     * @return true, jeśli dane zostały zaktualizowane; false, jeśli identyfikator jest zajęty przez aktywny czujnik.
     */
    public synchronized boolean updateRegistration(String strefa, String host, int port, long nowMillis) {
        if (this.status != SensorStatus.BRAK_LACZNOSCI) {
            return false;
        }
        this.strefa = strefa;
        this.host = host;
        this.port = port;
        this.lastHeartbeatMillis = nowMillis;
        this.status = SensorStatus.OK;
        this.disconnectAlarmRaised = false;
        return true;
    }

    /**
     * Rejestruje odebranie sygnału życia (HB).
     *
     * @return true, jeśli czujnik właśnie odzyskał łączność po stanie BRAK_LACZNOSCI.
     */
    public synchronized boolean recordHeartbeat(long nowMillis) {
        this.lastHeartbeatMillis = nowMillis;
        boolean recovered = (this.status == SensorStatus.BRAK_LACZNOSCI);
        if (recovered) {
            this.status = SensorStatus.OK;
            this.disconnectAlarmRaised = false;
        }
        return recovered;
    }

    /**
     * Ustawia stan czujnika na ALARM (po wykryciu ruchu w stanie uzbrojonym).
     */
    public synchronized void markMotionAlarm() {
        this.status = SensorStatus.ALARM;
    }

    /**
     * Sprawdza, czy upłynął czas 3T od ostatniego HB. Jeśli tak i alarm za tę utratę łączności
     * nie był jeszcze wywołany, oznacza czujnik jako BRAK_LACZNOSCI.
     *
     * @return true, jeśli właśnie wykryto utratę łączności i należy podnieść alarm.
     */
    public synchronized boolean checkHeartbeatTimeout(long nowMillis, long timeoutMillis) {
        if (nowMillis - this.lastHeartbeatMillis > timeoutMillis) {
            this.status = SensorStatus.BRAK_LACZNOSCI;
            if (!this.disconnectAlarmRaised) {
                this.disconnectAlarmRaised = true;
                return true;
            }
        }
        return false;
    }

    /**
     * Potwierdzenie alarmu przez operatora: czujnik ze stanem ALARM wraca do OK.
     * Jeśli czujnik nadal nie ma łączności, pozostaje w stanie BRAK_LACZNOSCI.
     */
    public synchronized void acknowledgeAlarm() {
        if (this.status == SensorStatus.ALARM) {
            this.status = SensorStatus.OK;
        }
    }
}
