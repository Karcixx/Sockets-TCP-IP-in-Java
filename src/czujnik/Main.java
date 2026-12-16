package czujnik;

import java.io.IOException;
import java.net.BindException;
import java.util.Scanner;

/**
 * Punkt wejścia aplikacji Czujnik.
 *
 * Uruchomienie:
 *   java czujnik.Main <id> <strefa> <port> <hostCentrali:portCentrali> [wlasnyHost]
 * lub:
 *   java czujnik.Main <id> <strefa> <port> <hostCentrali> <portCentrali> [wlasnyHost]
 *
 * Przykład:
 *   java czujnik.Main R1 salon 6001 localhost:5000
 *   java czujnik.Main R2 kuchnia 6002 localhost:5000
 *   java czujnik.Main R3 korytarz 6003 localhost:5000
 */
public class Main {
    public static void main(String[] args) {
        if (args.length < 4 || args.length > 6) {
            wyswietlUzycie();
            return;
        }

        String id = args[0].trim();
        String strefa = args[1].trim();
        if (id.isEmpty() || strefa.isEmpty() || id.contains(";") || strefa.contains(";")) {
            System.err.println("Identyfikator i strefa nie mogą być puste ani zawierać znaku ';'.");
            return;
        }

        int minPort = 1024;
        int maxPort = 65535;
        int ownPort;
        try {
            ownPort = Integer.parseInt(args[2].trim());
            if (ownPort < minPort || ownPort > maxPort) {
                System.err.println("Port czujnika musi być w zakresie "
                        + minPort + ".." + maxPort
                        + " (porty 0..1023 są zarezerwowane przez system).");
                return;
            }
        } catch (NumberFormatException e) {
            System.err.println("Niepoprawny port czujnika: " + args[2]);
            return;
        }

        String centralaHost;
        int centralaPort;
        String ownHost = "localhost";

        if (args[3].contains(":")) {
            String[] addrParts = args[3].split(":", 2);
            centralaHost = addrParts[0].trim();
            try {
                centralaPort = Integer.parseInt(addrParts[1].trim());
            } catch (NumberFormatException e) {
                System.err.println("Niepoprawny port centrali w adresie: " + args[3]);
                return;
            }
            if (args.length >= 5) {
                ownHost = args[4].trim();
            }
        } else {
            if (args.length < 5) {
                System.err.println("Podaj adres centrali jako host:port albo jako dwa osobne argumenty <host> <port>.");
                wyswietlUzycie();
                return;
            }
            centralaHost = args[3].trim();
            try {
                centralaPort = Integer.parseInt(args[4].trim());
            } catch (NumberFormatException e) {
                System.err.println("Niepoprawny port centrali: " + args[4]);
                return;
            }
            if (args.length >= 6) {
                ownHost = args[5].trim();
            }
        }

        if (centralaHost.isEmpty() || ownHost.isEmpty() || ownHost.contains(";")) {
            System.err.println("Niepoprawne parametry hosta.");
            return;
        }
        if (centralaPort < minPort || centralaPort > maxPort) {
            System.err.println("Port centrali musi być w zakresie "
                    + minPort + ".." + maxPort
                    + " (porty 0..1023 są zarezerwowane przez system).");
            return;
        }
        String normOwnHost = ownHost.trim().toLowerCase();
        if ("127.0.0.1".equals(normOwnHost) || "::1".equals(normOwnHost)) {
            normOwnHost = "localhost";
        }
        String normCentralaHost = centralaHost.trim().toLowerCase();
        if ("127.0.0.1".equals(normCentralaHost) || "::1".equals(normCentralaHost)) {
            normCentralaHost = "localhost";
        }
        if (normOwnHost.equals(normCentralaHost) && ownPort == centralaPort) {
            System.err.println("Port czujnika (" + ownPort + ") na hoście " + ownHost
                    + " nie może być taki sam jak port centrali (" + centralaPort + ").");
            return;
        }

        Czujnik czujnik = new Czujnik(id, strefa, ownHost, ownPort, centralaHost, centralaPort);
        try {
            czujnik.start();
        } catch (BindException e) {
            System.err.println("Nie udało się uruchomić czujnika: port " + ownPort
                    + " jest już zajęty przez inny proces (np. inny czujnik) lub brak uprawnień ("
                    + e.getMessage() + ").");
            return;
        } catch (IOException e) {
            System.err.println("Nie udało się uruchomić czujnika na porcie " + ownPort + ": " + e.getMessage());
            return;
        }

        wyswietlPomoc();

        try (Scanner scanner = new Scanner(System.in)) {
            while (scanner.hasNextLine()) {
                String cmd = scanner.nextLine().trim().toLowerCase();
                if (cmd.isEmpty()) {
                    continue;
                }

                switch (cmd) {
                    case "ruch":
                        czujnik.symulujRuch();
                        break;
                    case "awaria":
                        czujnik.przelaczAwarie();
                        break;
                    case "status":
                        czujnik.wyswietlStatus();
                        break;
                    case "pomoc":
                    case "help":
                        wyswietlPomoc();
                        break;
                    case "koniec":
                    case "exit":
                    case "quit":
                        czujnik.stop();
                        return;
                    default:
                        System.out.println("Nieznana komenda: '" + cmd + "'. Wpisz 'pomoc', aby zobaczyć dostępne komendy.");
                        break;
                }
            }
        } finally {
            czujnik.stop();
        }
    }

    private static void wyswietlUzycie() {
        System.err.println("Użycie:");
        System.err.println("  java czujnik.Main <id> <strefa> <port> <hostCentrali:portCentrali> [wlasnyHost]");
        System.err.println("  java czujnik.Main <id> <strefa> <port> <hostCentrali> <portCentrali> [wlasnyHost]");
        System.err.println("Przykład:");
        System.err.println("  java czujnik.Main R1 salon 6001 localhost:5000");
    }

    private static void wyswietlPomoc() {
        System.out.println("""
                Dostępne komendy czujnika:
                  ruch    - symuluje wykrycie ruchu (wysyła RUCH tylko gdy system jest UZBROJONY)
                  awaria  - włącza/wyłącza tryb awarii (wstrzymuje sygnały życia HB bez zamykania programu)
                  status  - wyświetla stan czujnika (uzbrojony/rozbrojony) oraz stan połączenia z centralą
                  pomoc   - wyświetla tę listę komend
                  koniec  - wyrejestrowuje czujnik (BYE) i kończy pracę""");
    }
}
