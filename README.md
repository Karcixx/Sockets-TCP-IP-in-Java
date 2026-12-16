# System alarmowy – Centrala i Czujniki ruchu (TCP Socket / ServerSocket)

Aplikacja rozproszona w języku Java realizująca system monitoringu z centralą alarmową oraz niezależnymi czujnikami ruchu komunikującymi się wyłącznie za pomocą gniazd TCP (`java.net.Socket` / `java.net.ServerSocket`).

## Specyfikacja protokołu komunikacyjnego

- **Transport:** TCP (`Socket` / `ServerSocket`), **krótkie połączenia** (1 komunikat = 1 połączenie: połącz → wyślij 1 linię → odbierz 1 linię odpowiedzi → zamknij w `try-with-resources`).
- **Format:** tekstowy, jedna linia zakończona znakiem nowej linii (`\n`), kodowanie **UTF-8**.
- **Separator pól:** średnik `;` (identyfikatory i nazwy stref nie mogą zawierać znaku `;`).
- **Parametry czasowe:** interwał sygnału życia `T = 5 s`, limit czasu bez sygnału życia `3T = 15 s`.

### Komunikaty `Czujnik -> Centrala`

| Komunikat | Opis | Poprawna odpowiedź | Możliwe błędy |
|---|---|---|---|
| `REG;<id>;<strefa>;<host>;<port>` | Rejestracja czujnika z podaniem adresu jego gniazda serwerowego (dozwolone porty `1024..65535`) | `OK;UZBROJONY` lub `OK;ROZBROJONY` | `ERR;bledny_format_REG`, `ERR;puste_pola_REG`, `ERR;niepoprawny_port`, `ERR;port_poza_zakresem`, `ERR;kolizja_portu_centrali`, `ERR;zajety_port_czujnika`, `ERR;zajety_identyfikator` |
| `HB;<id>` | Cykliczny sygnał życia (wysyłany co `T = 5 s`) | `OK` | `ERR;bledny_format_HB`, `ERR;nieznany_czujnik` |
| `RUCH;<id>` | Zgłoszenie wykrycia ruchu (wysyłane wyłącznie gdy czujnik jest uzbrojony) | `OK` | `ERR;bledny_format_RUCH`, `ERR;nieznany_czujnik` |
| `BYE;<id>` | Normalne wyrejestrowanie czujnika przed zamknięciem | `OK` | `ERR;bledny_format_BYE`, `ERR;nieznany_czujnik` |
| *(pusty / nieznany)* | Komunikat niepasujący do żadnej komendy | — | `ERR;pusty_komunikat`, `ERR;nieznana_komenda` |

### Komunikaty `Centrala -> Czujnik`

| Komunikat | Opis | Poprawna odpowiedź | Możliwe błędy |
|---|---|---|---|
| `UZBROJ` | Polecenie przejścia czujnika w stan `UZBROJONY` | `OK` | — |
| `ROZBROJ` | Polecenie przejścia czujnika w stan `ROZBROJONY` | `OK` | — |
| *(pusty / nieznany)* | Nieobsługiwane polecenie | — | `ERR;pusty_komunikat`, `ERR;nieznana_komenda` |

### Obsługa sytuacji błędnych i brzegowych
- **Walidacja portów i kolizji adresów:** centrala i czujniki przyjmują wyłącznie porty użytkownika z zakresu `1024..65535` (porty systemowe `0..1023` są odrzucane jako `ERR;port_poza_zakresem` lub przy starcie CLI). Próba otwarcia już zajętego portu daje czytelny komunikat (`BindException`). Centrala odrzuca również rejestrację na swoim własnym porcie (`ERR;kolizja_portu_centrali`) oraz na adresie `host:port` zajętym już przez inny aktywny czujnik (`ERR;zajety_port_czujnika`).
- **Zduplikowany identyfikator przy `REG`:** próba rejestracji z identyfikatorem należącym do aktywnego czujnika (stan inny niż `BRAK ŁĄCZNOŚCI`) jest odrzucana błędem `ERR;zajety_identyfikator`; po wyrejestrowaniu (`BYE`) lub utracie łączności (`BRAK ŁĄCZNOŚCI`) ponowna rejestracja tego identyfikatora jest dozwolona.
- **Nieznany czujnik przy `HB`:** jeśli centrala została zrestartowana i zwraca `ERR;nieznany_czujnik`, czujnik automatycznie ponawia rejestrację (`REG`) i synchronizuje stan uzbrojenia.
- **Brak dostępności centrali:** czujnik nie kończy działania, oznacza stan połączenia jako rozłączony i co `T` sekund ponawia próbę rejestracji / `HB`.
- **Niedostarczenie `UZBROJ`/`ROZBROJ` do czujnika:** centrala używa timeoutów połączenia i odczytu, odnotowuje błąd w dzienniku zdarzeń (`centrala_dziennik.txt`) i kontynuuje rozsyłanie do pozostałych czujników.
- **Brak sygnału życia przez `3T` (15 s):** wątek monitorujący centrali (`ScheduledExecutorService`) oznacza czujnik jako `BRAK ŁĄCZNOŚCI` i wywołuje alarm niezależnie od tego, czy system jest uzbrojony, czy rozbrojony.
- **Błędne ramki / zerwane połączenie:** centrala i czujnik zawsze łapią wyjątki I/O oraz walidują liczbę i poprawność pól, odpowiadając `ERR;opis` i nie przerywając działania.

## Kompilacja i uruchomienie

Z katalogu głównego projektu:

```bash
mkdir -p out
javac -encoding UTF-8 -d out src/centrala/*.java src/czujnik/*.java
```

### 1. Uruchomienie centrali (Terminal 1)

```bash
java -cp out centrala.Main 5000
```

Komendy centrali: `uzbroj`, `rozbroj`, `potwierdz`, `lista`, `dziennik`, `status`, `pomoc`, `koniec`.

### 2. Uruchomienie co najmniej 3 czujników (Terminale 2, 3, 4)

```bash
java -cp out czujnik.Main R1 salon 6001 localhost:5000
java -cp out czujnik.Main R2 kuchnia 6002 localhost:5000
java -cp out czujnik.Main R3 korytarz 6003 localhost:5000
```

Komendy czujnika: `ruch`, `awaria`, `status`, `pomoc`, `koniec`.
