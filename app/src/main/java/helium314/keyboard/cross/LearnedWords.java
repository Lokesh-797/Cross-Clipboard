// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Words typed on this device (any language, e.g. Hinglish), with what usually follows them. */
public final class LearnedWords {
    private static final int MIN_COUNT = 2; // a single typo is not suggested
    private static final int MAX_ENTRIES = 30_000;
    private final Map<String, Integer> words = new HashMap<>();
    private final Map<String, Map<String, Integer>> followers = new HashMap<>();
    private int unsaved;

    private static boolean isWord(String s) {
        if (s == null || s.isEmpty() || s.length() > 32) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // no digits: never remember OTPs, numbers or most passwords
            if (!Character.isLetter(c) && c != '\'' && Character.getType(c) != Character.NON_SPACING_MARK
                    && Character.getType(c) != Character.COMBINING_SPACING_MARK) return false;
        }
        return true;
    }

    public synchronized void learn(String previous, String word) {
        if (!isWord(word)) return;
        String w = word.toLowerCase(Locale.ROOT);
        words.merge(w, 1, Integer::sum);
        if (isWord(previous))
            followers.computeIfAbsent(previous.toLowerCase(Locale.ROOT), k -> new HashMap<>()).merge(w, 1, Integer::sum);
        if (words.size() > MAX_ENTRIES) {
            words.values().removeIf(v -> v < MIN_COUNT);
            if (words.size() > MAX_ENTRIES) {
                int drop = words.size() - MAX_ENTRIES;
                java.util.Iterator<Map.Entry<String, Integer>> it = words.entrySet().iterator();
                while (it.hasNext() && drop > 0) {
                    if (it.next().getValue() <= MIN_COUNT) { it.remove(); drop--; }
                }
            }
        }
        if (followers.size() > MAX_ENTRIES) {
            followers.values().removeIf(Map::isEmpty);
            int drop = followers.size() - MAX_ENTRIES;
            if (drop > 0) {
                java.util.Iterator<String> it = followers.keySet().iterator();
                while (it.hasNext() && drop > 0) { it.next(); it.remove(); drop--; }
            }
        }
        unsaved++;
    }

    /** Suggestions for a partly typed word, or for the next word if prefix is empty. */
    public synchronized List<String> suggest(String previous, String prefix, int limit) {
        String p = prefix.toLowerCase(Locale.ROOT);
        Map<String, Integer> next = previous == null ? null : followers.get(previous.toLowerCase(Locale.ROOT));
        Map<String, Integer> pool = p.isEmpty() ? next : words;
        List<String> result = new ArrayList<>();
        if (pool == null) return result;
        List<Map.Entry<String, Integer>> matches = new ArrayList<>();
        for (Map.Entry<String, Integer> e : pool.entrySet()) {
            if (e.getValue() >= MIN_COUNT && e.getKey().startsWith(p) && !e.getKey().equals(p)) matches.add(e);
        }
        matches.sort((a, b) -> {
            if (next != null) { // words that usually follow the previous one come first
                int byContext = Integer.compare(next.getOrDefault(b.getKey(), 0), next.getOrDefault(a.getKey(), 0));
                if (byContext != 0) return byContext;
            }
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        for (int i = 0; i < matches.size() && i < limit; i++) result.add(matches.get(i).getKey());
        return result;
    }

    public synchronized int size() { return words.size(); }

    public synchronized boolean needsSave() { return unsaved >= 10; }

    public synchronized void clear() {
        words.clear();
        followers.clear();
        unsaved = 0;
    }

    public synchronized void load(File file) {
        if (!file.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] f = line.split("\t");
                if (f.length == 2) words.put(f[0], Integer.parseInt(f[1]));
                else if (f.length == 3) followers.computeIfAbsent(f[0], k -> new HashMap<>()).put(f[1], Integer.parseInt(f[2]));
            }
        } catch (IOException | NumberFormatException ignored) {
        }
    }

    public synchronized void save(File file) {
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, Integer> e : words.entrySet()) w.write(e.getKey() + "\t" + e.getValue() + "\n");
            for (Map.Entry<String, Map<String, Integer>> p : followers.entrySet())
                for (Map.Entry<String, Integer> e : p.getValue().entrySet())
                    w.write(p.getKey() + "\t" + e.getKey() + "\t" + e.getValue() + "\n");
        } catch (IOException e) {
            return;
        }
        if (tmp.renameTo(file)) unsaved = 0;
    }
}
