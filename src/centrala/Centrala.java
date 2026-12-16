package centrala;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Centrala systemu alarmowego.
 *
 * Architektura wątków:
 * 1. Wątek nasłuchujący (acceptThread) - oczekuje na połączenia TCP w pętli ServerSocket.accept().
 * 2. Pula wątków roboczych (clientPool) - obsługuje przychodzące połączenia od czujników.
 * 3. Wątek harmonogramu (heartbeatScheduler) - co 1 sekundę sprawdza, czy któryś czujnik nie przekroczył 3T.
 * 4. Wątek główny (Main) - obsługuje interfejs konsolowy operatora bez blokowania sieci.
 *
 * Protokół tekstowy (UTF-8, 1 linia = 1 komunikat, krótkie połączenia):
 * Czujnik -> Centrala:
 *   REG;id;strefa;host;port   -> odp: OK;UZBROJONY | OK;ROZBROJONY | ERR;opis
 *   HB;id                     -> odp: OK | ERR;opis
 *   RUCH;id                   -> odp: OK | ERR;opis
 *   BYE;id                    -> odp: OK | ERR;opis
 * Centrala -> Czujnik:
 *   UZBROJ                    -> odp: OK | ERR;opis
 *   ROZBROJ                   -> odp: OK | ERR;opis
 */
public class Centrala {
    private int minUserPort = 1024;
    private int maxPort = 65535;
    private int heartbeatIntervalSec = 5;              // T = 5 s
    private long heartbeatTimeoutMillis = 3L * heartbeatIntervalSec * 1000L; // 3T = 15 s
    private int socketConnectTimeoutMs = 2000;
    private int socketReadTimeoutMs = 3000;
    private DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss");

    private int port;
    private Map<String, SensorInfo> czujniki = new ConcurrentHashMap<>();
    private EventLogger logger;

    private AtomicBoolean running = new AtomicBoolean(false);
    private AtomicBoolean alarmActive = new AtomicBoolean(false);
    private volatile StateofSystem systemState = StateofSystem.ROZBROJONY;
    private volatile String lastAlarmReason = "Brak";

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService clientPool;
    private ScheduledExecutorService heartbeatScheduler;

    public Centrala(int port) {
        this.port = port;
        this.logger = new EventLogger(Path.of("centrala_dziennik.txt"));
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }

        // Otwieramy gniazdo serwerowe raz (unikamy podwójnego bindowania portu)
        serverSocket = new ServerSocket(port);
        clientPool = Executors.newCachedThreadPool();
        heartbeatScheduler = Executors.newSingleThreadScheduledExecutor();

        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                nasluchuj();
            }
        }, "centrala-accept-loop");
        acceptThread.start();

        // Co 1 sekundę sprawdzamy, czy którykolwiek czujnik nie przekroczył czasu 3T bez sygnału HB
        heartbeatScheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                sprawdzSygnalyZycia();
            }
        }, 1, 1, TimeUnit.SECONDS);

        logger.info("Centrala uruchomiona na porcie " + port
                + " (stan początkowy: " + systemState
                + ", T=" + heartbeatIntervalSec + "s, timeout 3T=" + (heartbeatTimeoutMillis / 1000) + "s)");
    }

    private void nasluchuj() {
        while (running.get()) {
            try {
                Socket clientSocket = serverSocket.accept();
                clientPool.submit(new Runnable() {
                    @Override
                    public void run() {
                        obsluzKlienta(clientSocket);
                    }
                });
            } catch (SocketException e) {
                if (running.get()) {
                    logger.warn("Błąd gniazda serwerowego: " + e.getMessage());
                }
                // Gdy running == false, wyjątek pochodzi z normalnego serverSocket.close() w stop()
            } catch (IOException e) {
                if (running.get()) {
                    logger.warn("Błąd podczas akceptowania połączenia: " + e.getMessage());
                }
            }
        }
    }

    private void obsluzKlienta(Socket s) {
        try (Socket socket = s) {
            socket.setSoTimeout(socketReadTimeoutMs);

            try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                String line = in.readLine();
                if (line == null || line.isBlank()) {
                    out.println("ERR;pusty_komunikat");
                    return;
                }

                String response = przetworzKomunikat(line.trim());
                out.println(response);
            }
        } catch (IOException e) {
            logger.warn("Przerwane lub błędne połączenie od klienta: " + e.getMessage());
        } catch (Exception e) {
            logger.warn("Nieoczekiwany błąd obsługi klienta: " + e.getMessage());
        }
    }

    private String przetworzKomunikat(String line) {
        String[] parts = line.split(";", -1);
        String command = parts[0].trim();

        switch (command) {
            case "REG":
                return obsluzRejestracje(parts);
            case "HB":
                return obsluzHeartbeat(parts);
            case "RUCH":
                return obsluzRuch(parts);
            case "BYE":
                return obsluzWyrejestrowanie(parts);
            default:
                logger.warn("Odebrano nieznaną komendę: " + line);
                return "ERR;nieznana_komenda";
        }
    }

    private boolean czyPoprawnyPortUzytkownika(int p) {
        return p >= minUserPort && p <= maxPort;
    }

    private boolean czyHostLokalny(String host) {
        String norm = normalizujHost(host);
        return "localhost".equals(norm);
    }

    private boolean czyTenSamHost(String h1, String h2) {
        return normalizujHost(h1).equals(normalizujHost(h2));
    }

    private String normalizujHost(String h) {
        if (h == null) {
            return "";
        }
        String trimmed = h.trim().toLowerCase();
        if ("localhost".equals(trimmed) || "127.0.0.1".equals(trimmed) || "::1".equals(trimmed)) {
            return "localhost";
        }
        return trimmed;
    }

    private String obsluzRejestracje(String[] parts) {
        if (parts.length != 5) {
            logger.warn("Błędny format REG (oczekiwano 5 pól): " + String.join(";", parts));
            return "ERR;bledny_format_REG";
        }

        String id = parts[1].trim();
        String strefa = parts[2].trim();
        String host = parts[3].trim();
        String portStr = parts[4].trim();

        if (id.isEmpty() || strefa.isEmpty() || host.isEmpty()) {
            return "ERR;puste_pola_REG";
        }

        int sensorPort;
        try {
            sensorPort = Integer.parseInt(portStr);
            if (!czyPoprawnyPortUzytkownika(sensorPort)) {
                logger.warn("Odrzucono rejestrację czujnika '" + id + "' – port " + sensorPort
                        + " poza dozwolonym zakresem użytkownika (" + minUserPort + ".." + maxPort + ").");
                return "ERR;port_poza_zakresem";
            }
        } catch (NumberFormatException e) {
            return "ERR;niepoprawny_port";
        }

        if (czyHostLokalny(host) && sensorPort == this.port) {
            logger.warn("Odrzucono rejestrację czujnika '" + id + "' – port " + sensorPort
                    + " koliduje z portem nasłuchu samej centrali (" + this.port + ").");
            return "ERR;kolizja_portu_centrali";
        }

        long now = System.currentTimeMillis();
        synchronized (czujniki) {
            SensorInfo existing = czujniki.get(id);
            if (existing != null && existing.getStatus() != SensorStatus.BRAK_LACZNOSCI) {
                logger.warn("Odrzucono rejestrację – identyfikator '" + id + "' jest już zajęty przez aktywny czujnik ("
                        + host + ":" + sensorPort + ").");
                return "ERR;zajety_identyfikator";
            }

            for (SensorInfo other : czujniki.values()) {
                if (!other.getId().equals(id)
                        && other.getStatus() != SensorStatus.BRAK_LACZNOSCI
                        && czyTenSamHost(other.getHost(), host)
                        && other.getPort() == sensorPort) {
                    logger.warn("Odrzucono rejestrację czujnika '" + id + "' – adres " + host + ":" + sensorPort
                            + " jest już zajęty przez aktywny czujnik '" + other.getId() + "'.");
                    return "ERR;zajety_port_czujnika";
                }
            }

            if (existing == null) {
                czujniki.put(id, new SensorInfo(id, strefa, host, sensorPort, now));
            } else {
                if (!existing.updateRegistration(strefa, host, sensorPort, now)) {
                    logger.warn("Odrzucono rejestrację – identyfikator '" + id + "' jest już zajęty przez aktywny czujnik ("
                            + host + ":" + sensorPort + ").");
                    return "ERR;zajety_identyfikator";
                }
            }
        }

        StateofSystem currentState = systemState;
        logger.info("Zarejestrowano czujnik " + id + " [strefa=" + strefa + ", adres=" + host + ":" + sensorPort
                + "], przekazano stan: " + currentState);
        return "OK;" + currentState.name();
    }

    private String obsluzHeartbeat(String[] parts) {
        if (parts.length != 2 || parts[1].trim().isEmpty()) {
            return "ERR;bledny_format_HB";
        }

        String id = parts[1].trim();
        SensorInfo info = czujniki.get(id);
        if (info == null) {
            logger.warn("Otrzymano HB od nieznanego czujnika: " + id);
            return "ERR;nieznany_czujnik";
        }

        boolean recovered = info.recordHeartbeat(System.currentTimeMillis());
        if (recovered) {
            logger.info("Odzyskano łączność z czujnikiem " + id + " (" + info.getStrefa() + ") -> stan OK");
        }
        return "OK";
    }

    private String obsluzRuch(String[] parts) {
        if (parts.length != 2 || parts[1].trim().isEmpty()) {
            return "ERR;bledny_format_RUCH";
        }

        String id = parts[1].trim();
        SensorInfo info = czujniki.get(id);
        if (info == null) {
            logger.warn("Otrzymano RUCH od nieznanego czujnika: " + id);
            return "ERR;nieznany_czujnik";
        }

        if (systemState == StateofSystem.UZBROJONY) {
            info.markMotionAlarm();
            String reason = "WYKRYTO RUCH – czujnik " + id + " (strefa: " + info.getStrefa() + ")";
            wywolajAlarm(reason);
        } else {
            logger.info("Odebrano zgłoszenie RUCH od czujnika " + id + " w stanie ROZBROJONY – zignorowano.");
        }
        return "OK";
    }

    private String obsluzWyrejestrowanie(String[] parts) {
        if (parts.length != 2 || parts[1].trim().isEmpty()) {
            return "ERR;bledny_format_BYE";
        }

        String id = parts[1].trim();
        SensorInfo removed = czujniki.remove(id);
        if (removed == null) {
            logger.warn("Próba wyrejestrowania nieznanego czujnika: " + id);
            return "ERR;nieznany_czujnik";
        }

        logger.info("Wyrejestrowano czujnik " + id + " (" + removed.getStrefa() + ")");
        return "OK";
    }

    private void sprawdzSygnalyZycia() {
        long now = System.currentTimeMillis();
        for (SensorInfo info : czujniki.values()) {
            if (info.checkHeartbeatTimeout(now, heartbeatTimeoutMillis)) {
                String reason = "BRAK ŁĄCZNOŚCI (awaria/sabotaż) – czujnik " + info.getId()
                        + " (strefa: " + info.getStrefa() + "), brak sygnału życia przez >"
                        + (heartbeatTimeoutMillis / 1000) + "s";
                wywolajAlarm(reason);
            }
        }
    }

    private void wywolajAlarm(String reason) {
        lastAlarmReason = reason;
        alarmActive.set(true);
        logger.alarm("!!! ALARM AKTYWNY !!! " + reason + " (wpisz 'potwierdz', aby potwierdzić alarm)");
    }

    // ==================== POLECENIA OPERATORA ====================

    public void uzbroj() {
        zmienStanSystemu(StateofSystem.UZBROJONY, "UZBROJ");
    }

    public void rozbroj() {
        zmienStanSystemu(StateofSystem.ROZBROJONY, "ROZBROJ");
    }

    private void zmienStanSystemu(StateofSystem nowyStan, String komenda) {
        systemState = nowyStan;
        logger.info("Zmieniono stan systemu na: " + nowyStan + ". Rozsyłanie polecenia " + komenda + " do czujników...");

        List<SensorInfo> lista = new ArrayList<>(czujniki.values());
        if (lista.isEmpty()) {
            logger.info("Brak zarejestrowanych czujników do powiadomienia.");
            return;
        }

        for (SensorInfo sensor : lista) {
            wyslijPolecenieDoCzujnika(sensor, komenda);
        }
    }

    private void wyslijPolecenieDoCzujnika(SensorInfo sensor, String komenda) {
        String id = sensor.getId();
        String host = sensor.getHost();
        int sensorPort = sensor.getPort();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, sensorPort), socketConnectTimeoutMs);
            socket.setSoTimeout(socketReadTimeoutMs);

            try (PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {

                out.println(komenda);
                String response = in.readLine();
                if ("OK".equals(response)) {
                    logger.info("Dostarczono " + komenda + " do czujnika " + id
                            + " (" + host + ":" + sensorPort + ") -> OK");
                } else {
                    logger.warn("Czujnik " + id + " zwrócił nieoczekiwaną odpowiedź na "
                            + komenda + ": " + response);
                }
            }
        } catch (IOException e) {
            logger.warn("Nie udało się dostarczyć polecenia " + komenda + " do czujnika "
                    + id + " (" + host + ":" + sensorPort + "): " + e.getMessage());
        }
    }

    public void potwierdzAlarm() {
        if (!alarmActive.get()) {
            System.out.println("Obecnie nie ma aktywnego alarmu.");
            return;
        }

        alarmActive.set(false);
        for (SensorInfo info : czujniki.values()) {
            info.acknowledgeAlarm();
        }
        logger.info("Operator potwierdził i wyciszył alarm (ostatnia przyczyna: " + lastAlarmReason + ").");
    }

    public void wyswietlStatus() {
        System.out.println("=== STATUS CENTRALI ===");
        System.out.println("Port nasłuchu : " + port);
        System.out.println("Stan systemu  : " + systemState);
        System.out.println("Alarm aktywny : " + (alarmActive.get() ? "TAK (" + lastAlarmReason + ")" : "NIE"));
        System.out.println("Liczba czujn. : " + czujniki.size());
        System.out.println("Plik dziennika: " + logger.getLogFilePath().toAbsolutePath());
    }

    public void wyswietlCzujniki() {
        List<SensorInfo> lista = new ArrayList<>(czujniki.values());
        lista.sort(new Comparator<SensorInfo>() {
            @Override
            public int compare(SensorInfo a, SensorInfo b) {
                return a.getId().compareTo(b.getId());
            }
        });

        System.out.println("=== LISTA CZUJNIKÓW (" + lista.size() + ") ===");
        if (lista.isEmpty()) {
            System.out.println("(brak zarejestrowanych czujników)");
            return;
        }

        long now = System.currentTimeMillis();
        System.out.printf("%-10s %-15s %-22s %-20s %-16s%n",
                "ID", "STREFA", "ADRES", "OSTATNI HB", "STAN");
        System.out.println("-------------------------------------------------------------------------------------");
        for (SensorInfo s : lista) {
            long lastHb = s.getLastHeartbeatMillis();
            String hbTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(lastHb), ZoneId.systemDefault())
                    .format(timeFmt);
            long agoSec = Math.max(0, (now - lastHb) / 1000);
            System.out.printf("%-10s %-15s %-22s %-20s %-16s%n",
                    s.getId(),
                    s.getStrefa(),
                    s.getHost() + ":" + s.getPort(),
                    hbTime + " (" + agoSec + "s temu)",
                    s.getStatus().getLabel());
        }
    }

    public void wyswietlDziennik() {
        List<String> entries = logger.getEntries();
        System.out.println("=== DZIENNIK ZDARZEŃ (" + entries.size() + " wpisów) ===");
        if (entries.isEmpty()) {
            System.out.println("(dziennik jest pusty)");
            return;
        }
        for (String entry : entries) {
            System.out.println(entry);
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }

        logger.info("Zamykanie centrali...");
        if (heartbeatScheduler != null) {
            heartbeatScheduler.shutdownNow();
        }
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                System.err.println("Błąd zamykania ServerSocket: " + e.getMessage());
            }
        }
        if (clientPool != null) {
            clientPool.shutdown();
            try {
                if (!clientPool.awaitTermination(3, TimeUnit.SECONDS)) {
                    clientPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                clientPool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        logger.info("Centrala została zatrzymana.");
    }
}
