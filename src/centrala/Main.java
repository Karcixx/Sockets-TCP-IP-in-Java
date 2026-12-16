package centrala;

import java.io.IOException;
import java.net.BindException;
import java.util.Scanner;

/**
 * Punkt wejścia aplikacji Centrala.
 * Uruchomienie: java centrala.Main [port]
 * Domyślny port: 5000.
 */
public class Main {
    public static void main(String[] args) {
        int port = 5000;
        int minPort = 1024;
        int maxPort = 65535;
        if (args.length >= 1) {
            try {
                port = Integer.parseInt(args[0]);
                if (port < minPort || port > maxPort) {
                    System.err.println("Port musi być w zakresie "
                            + minPort + ".." + maxPort
                            + " (porty 0..1023 są zarezerwowane przez system).");
                    return;
                }
            } catch (NumberFormatException e) {
                System.err.println("Niepoprawny numer portu: " + args[0]);
                System.err.println("Użycie: java centrala.Main [port]");
                return;
            }
        }

        Centrala centrala = new Centrala(port);
        try {
            centrala.start();
        } catch (BindException e) {
            System.err.println("Nie udało się uruchomić centrali: port " + port
                    + " jest już zajęty przez inny program lub brak do niego uprawnień (" + e.getMessage() + ").");
            return;
        } catch (IOException e) {
            System.err.println("Nie udało się uruchomić centrali na porcie " + port + ": " + e.getMessage());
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
                    case "uzbroj":
                        centrala.uzbroj();
                        break;
                    case "rozbroj":
                        centrala.rozbroj();
                        break;
                    case "potwierdz":
                        centrala.potwierdzAlarm();
                        break;
                    case "lista":
                    case "czujniki":
                        centrala.wyswietlCzujniki();
                        break;
                    case "dziennik":
                    case "log":
                        centrala.wyswietlDziennik();
                        break;
                    case "status":
                        centrala.wyswietlStatus();
                        break;
                    case "pomoc":
                    case "help":
                        wyswietlPomoc();
                        break;
                    case "koniec":
                    case "exit":
                    case "quit":
                        centrala.stop();
                        return;
                    default:
                        System.out.println("Nieznana komenda: '" + cmd + "'. Wpisz 'pomoc', aby zobaczyć dostępne komendy.");
                        break;
                }
            }
        } finally {
            centrala.stop();
        }
    }

    private static void wyswietlPomoc() {
        System.out.println("""
                Dostępne komendy centrali:
                  uzbroj     - uzbraja system i wysyła polecenie UZBROJ do czujników
                  rozbroj    - rozbraja system i wysyła polecenie ROZBROJ do czujników
                  potwierdz  - potwierdza i wycisza aktywny alarm
                  lista      - wyświetla listę zarejestrowanych czujników i ich stany
                  dziennik   - wyświetla dziennik zdarzeń (zapisywany również do pliku)
                  status     - wyświetla podsumowanie stanu centrali
                  pomoc      - wyświetla tę listę komend
                  koniec     - zamyka centralę""");
    }
}
