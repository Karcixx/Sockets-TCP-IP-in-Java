package czujnik;

import centrala.StateofSystem;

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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Aplikacja czujnika ruchu.
 *
 * Architektura wątków:
 * 1. Wątek nasłuchujący (serverThread) - odbiera polecenia UZBROJ/ROZBROJ z centrali na własnym ServerSocket.
 * 2. Wątek harmonogramu (scheduler) - co T sekund rejestruje czujnik (jeśli brak rejestracji) lub wysyła HB.
 * 3. Wątek główny (Main) - obsługuje polecenia użytkownika w konsoli (ruch, awaria, status, koniec).
 *
 * Uwaga: Czujnik NIE dziedziczy po Thread (kompozycja zamiast dziedziczenia) - dzięki temu unikamy
 * konfliktu z metodami Thread.start() i przestarzałym Thread.stop().
 */
public class Czujnik {
    private int heartbeatIntervalSec = 5; // T = 5 s
    private int socketConnectTimeoutMs = 2000;
    private int socketReadTimeoutMs = 3000;

    private String id;
    private String strefa;
    private String ownHost;
    private int ownPort;
    private String centralaHost;
    private int centralaPort;

    private AtomicBoolean running = new AtomicBoolean(false);
    private AtomicBoolean registered = new AtomicBoolean(false);
    private AtomicBoolean connectedToCentral = new AtomicBoolean(false);
    private AtomicBoolean faultMode = new AtomicBoolean(false);
    private volatile StateofSystem status = StateofSystem.ROZBROJONY;

    private ServerSocket serverSocket;
    private Thread serverThread;
    private ScheduledExecutorService scheduler;

    public Czujnik(String id, String strefa, String ownHost, int ownPort, String centralaHost, int centralaPort) {
        this.id = id;
        this.strefa = strefa;
        this.ownHost = ownHost;
        this.ownPort = ownPort;
        this.centralaHost = centralaHost;
        this.centralaPort = centralaPort;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }

        // 1. Najpierw otwieramy własne gniazdo serwerowe, aby po wysłaniu REG centrala mogła od razu się połączyć
        serverSocket = new ServerSocket(ownPort);
        serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                nasluchuj();
            }
        }, "czujnik-" + id + "-server");
        serverThread.start();

        System.out.println("[START] Czujnik " + id + " (strefa: " + strefa + ") nasłuchuje na "
                + ownHost + ":" + ownPort + ", centrala: " + centralaHost + ":" + centralaPort);

        // 2. Harmonogram co T sekund: rejestracja (jeśli niezarejestrowany) lub sygnał życia HB
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                cyklKomunikacji();
            }
        }, 0, heartbeatIntervalSec, TimeUnit.SECONDS);
    }

    private void nasluchuj() {
        while (running.get()) {
            try {
                Socket clientSocket = serverSocket.accept();
                obsluzPolecenieCentrali(clientSocket);
            } catch (SocketException e) {
                if (running.get()) {
                    System.err.println("[BŁĄD] Błąd gniazda serwerowego czujnika: " + e.getMessage());
                }
            } catch (IOException e) {
                if (running.get()) {
                    System.err.println("[BŁĄD] Błąd akceptowania połączenia od centrali: " + e.getMessage());
                }
            }
        }
    }

    private void obsluzPolecenieCentrali(Socket s) {
        try (Socket socket = s) {
            socket.setSoTimeout(socketReadTimeoutMs);

            try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                String line = in.readLine();
                if (line == null || line.isBlank()) {
                    out.println("ERR;pusty_komunikat");
                    return;
                }

                String cmd = line.trim();
                switch (cmd) {
                    case "UZBROJ":
                        status = StateofSystem.UZBROJONY;
                        connectedToCentral.set(true);
                        out.println("OK");
                        System.out.println("[CENTRALA -> CZUJNIK] Otrzymano UZBROJ -> stan czujnika: " + status);
                        break;
                    case "ROZBROJ":
                        status = StateofSystem.ROZBROJONY;
                        connectedToCentral.set(true);
                        out.println("OK");
                        System.out.println("[CENTRALA -> CZUJNIK] Otrzymano ROZBROJ -> stan czujnika: " + status);
                        break;
                    default:
                        out.println("ERR;nieznana_komenda");
                        System.err.println("[WARN] Nieznane polecenie od centrali: " + cmd);
                        break;
                }
            }
        } catch (IOException e) {
            System.err.println("[WARN] Błąd podczas obsługi połączenia od centrali: " + e.getMessage());
        }
    }

    private void cyklKomunikacji() {
        if (!running.get()) {
            return;
        }
        if (faultMode.get()) {
            // Tryb awarii: wstrzymujemy sygnały życia bez zamykania aplikacji
            return;
        }

        if (!registered.get()) {
            probaRejestracji();
        } else {
            wyslijHeartbeat();
        }
    }

    private void probaRejestracji() {
        String msg = "REG;" + id + ";" + strefa + ";" + ownHost + ";" + ownPort;
        try {
            String response = wyslijDoCentrali(msg);
            if (response != null && response.startsWith("OK;")) {
                String stateStr = response.substring(3).trim();
                status = StateofSystem.valueOf(stateStr);
                registered.set(true);
                connectedToCentral.set(true);
                System.out.println("[REG] Zarejestrowano w centrali. Bieżący stan systemu: " + status);
            } else {
                connectedToCentral.set(false);
                System.err.println("[REG] Odrzucono rejestrację przez centralę: " + response);
            }
        } catch (IllegalArgumentException e) {
            connectedToCentral.set(false);
            System.err.println("[REG] Niepoprawny stan systemu w odpowiedzi centrali: " + e.getMessage());
        } catch (IOException e) {
            connectedToCentral.set(false);
            System.err.println("[REG] Brak połączenia z centralą (" + centralaHost + ":" + centralaPort
                    + "): " + e.getMessage() + " – ponowna próba za " + heartbeatIntervalSec + "s.");
        }
    }

    private void wyslijHeartbeat() {
        try {
            String response = wyslijDoCentrali("HB;" + id);
            if ("OK".equals(response)) {
                boolean wasDisconnected = !connectedToCentral.getAndSet(true);
                if (wasDisconnected) {
                    System.out.println("[HB] Odzyskano połączenie z centralą.");
                }
            } else if (response != null && response.startsWith("ERR;nieznany_czujnik")) {
                // Np. centrala została zrestartowana – automatycznie ponawiamy rejestrację
                registered.set(false);
                connectedToCentral.set(false);
                System.out.println("[HB] Centrala nie rozpoznaje czujnika – ponawianie rejestracji...");
                probaRejestracji();
            } else {
                connectedToCentral.set(false);
                System.err.println("[HB] Nieoczekiwana odpowiedź centrali: " + response);
            }
        } catch (IOException e) {
            connectedToCentral.set(false);
            System.err.println("[HB] Nie udało się wysłać sygnału życia do centrali: " + e.getMessage()
                    + " – ponawianie co " + heartbeatIntervalSec + "s.");
        }
    }

    /**
     * Wysyła pojedynczy komunikat tekstowy (UTF-8) do centrali w osobnym, krótkim połączeniu TCP.
     */
    private String wyslijDoCentrali(String message) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(centralaHost, centralaPort), socketConnectTimeoutMs);
            socket.setSoTimeout(socketReadTimeoutMs);

            try (PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {

                out.println(message);
                return in.readLine();
            }
        }
    }

    // ==================== POLECENIA UŻYTKOWNIKA CZUJNIKA ====================

    public void symulujRuch() {
        if (status != StateofSystem.UZBROJONY) {
            System.out.println("[RUCH] Wykryto ruch w strefie '" + strefa
                    + "', ale czujnik jest ROZBROJONY – zgłoszenie pominięte.");
            return;
        }

        try {
            String response = wyslijDoCentrali("RUCH;" + id);
            if ("OK".equals(response)) {
                connectedToCentral.set(true);
                System.out.println("[RUCH] Wysłano zgłoszenie ruchu do centrali -> OK");
            } else if (response != null && response.startsWith("ERR;nieznany_czujnik")) {
                registered.set(false);
                connectedToCentral.set(false);
                System.err.println("[RUCH] Centrala nie zna czujnika – próba ponownej rejestracji.");
                probaRejestracji();
            } else {
                System.err.println("[RUCH] Centrala odpowiedziała błędem: " + response);
            }
        } catch (IOException e) {
            connectedToCentral.set(false);
            System.err.println("[RUCH] Nie udało się wysłać zgłoszenia ruchu (brak połączenia z centralą): " + e.getMessage());
        }
    }

    public void przelaczAwarie() {
        boolean nowaAwaria = !faultMode.get();
        faultMode.set(nowaAwaria);
        if (nowaAwaria) {
            System.out.println("[AWARIA] WŁĄCZONO tryb awarii – sygnały życia (HB) zostały wstrzymane bez zamykania aplikacji.");
        } else {
            System.out.println("[AWARIA] WYŁĄCZONO tryb awarii – wznawianie wysyłania sygnałów życia (HB).");
            // Natychmiastowy impuls po wyłączeniu awarii, żeby nie czekać całego okresu T
            if (scheduler != null && !scheduler.isShutdown()) {
                scheduler.execute(new Runnable() {
                    @Override
                    public void run() {
                        cyklKomunikacji();
                    }
                });
            }
        }
    }

    public void wyswietlStatus() {
        String stanPolaczenia;
        if (faultMode.get()) {
            stanPolaczenia = "AWARIA (sygnały HB wstrzymane)";
        } else if (registered.get() && connectedToCentral.get()) {
            stanPolaczenia = "POŁĄCZONY (zarejestrowany)";
        } else if (registered.get()) {
            stanPolaczenia = "BRAK POŁĄCZENIA (ponawianie HB...)";
        } else {
            stanPolaczenia = "NIEZAREJESTROWANY (ponawianie REG...)";
        }

        System.out.println("=== STATUS CZUJNIKA " + id + " ===");
        System.out.println("Strefa           : " + strefa);
        System.out.println("Własny adres     : " + ownHost + ":" + ownPort);
        System.out.println("Adres centrali   : " + centralaHost + ":" + centralaPort);
        System.out.println("Stan uzbrojenia  : " + status);
        System.out.println("Połączenie       : " + stanPolaczenia);
        System.out.println("Tryb awarii      : " + (faultMode.get() ? "TAK" : "NIE"));
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }

        System.out.println("[STOP] Zamykanie czujnika " + id + "...");
        if (scheduler != null) {
            scheduler.shutdownNow();
        }

        if (registered.get()) {
            try {
                String response = wyslijDoCentrali("BYE;" + id);
                System.out.println("[BYE] Wyrejestrowano z centrali -> " + response);
            } catch (IOException e) {
                System.err.println("[BYE] Nie udało się wyrejestrować (centrala niedostępna): " + e.getMessage());
            }
            registered.set(false);
        }

        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                System.err.println("[BŁĄD] Błąd zamykania gniazda serwerowego: " + e.getMessage());
            }
        }

        System.out.println("[STOP] Czujnik " + id + " zakończył działanie.");
    }
}
