package centrala;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Bezpieczny wątkowo dziennik zdarzeń centrali.
 * Przechowuje wpisy w pamięci (do wyświetlenia komendą "dziennik") oraz dopisuje je do pliku tekstowego UTF-8.
 */
public class EventLogger {
    private DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Path logFilePath;
    private List<String> entries = new ArrayList<>();

    public EventLogger(Path logFilePath) {
        this.logFilePath = logFilePath;
    }

    public synchronized void log(String level, String message) {
        String timestamp = LocalDateTime.now().format(formatter);
        String line = String.format("[%s] [%s] %s", timestamp, level, message);
        entries.add(line);
        System.out.println(line);
        appendToFile(line);
    }

    public void info(String message) {
        log("INFO", message);
    }

    public void warn(String message) {
        log("WARN", message);
    }

    public void alarm(String message) {
        log("ALARM", message);
    }

    public synchronized List<String> getEntries() {
        return new ArrayList<>(entries);
    }

    public synchronized Path getLogFilePath() {
        return logFilePath;
    }

    private void appendToFile(String line) {
        try (BufferedWriter writer = Files.newBufferedWriter(
                logFilePath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        )) {
            writer.write(line);
            writer.newLine();
        } catch (IOException e) {
            System.err.println("Nie udało się zapisać wpisu do pliku dziennika (" + logFilePath + "): " + e.getMessage());
        }
    }
}
