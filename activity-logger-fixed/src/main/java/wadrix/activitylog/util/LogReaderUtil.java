package wadrix.activitylog.util;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public class LogReaderUtil {
    public static List<String> readLastLines(File file, int lines) {
        ArrayList<String> result = new ArrayList<>();
        if (file == null || !file.isFile() || lines <= 0) {
            return result;
        }
        try {
            List<String> all = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            int start = Math.max(all.size() - lines, 0);
            for (int i = all.size() - 1; i >= start; i--) {
                result.add(all.get(i));
            }
        } catch (Exception ignored) {
            // The inspect command treats an unreadable file as empty.
        }
        return result;
    }
}
