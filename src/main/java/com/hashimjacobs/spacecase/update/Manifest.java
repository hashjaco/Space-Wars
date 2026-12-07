package com.hashimjacobs.spacecase.update;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code update.txt}, the list the release workflow attaches to every release.
 *
 * Plain text, one thing per line, for the same reason {@code net.Cloud} speaks comma-separated
 * fields: the game has no JSON parser and this does not need one. The first word of a line is what
 * it is about:
 *
 * <pre>
 * version 2.7
 * note Co-op helpers now earn rewards                    (one thing that is new, for the player)
 * windows    SpaceCase-2.7.msi           3f2a...e9   (platform, file, SHA-256)
 * jar-linux  space-case-linux.jar        91bc...04
 * </pre>
 *
 * Blank lines and lines starting with {@code #} are skipped, and so is any line that is not one of
 * those shapes, so a later release can add a kind of line without breaking an older game. That is
 * how {@code note} lines arrived: 2.8 and 2.9 pass over them. The {@code signature} lines that end
 * the file are {@link Signed}'s, and are gone by the time the text reaches here.
 */
public final class Manifest {

    /** One download: which platform it is for, its file name on the release, and its SHA-256. */
    public record Entry(String platform, String file, String sha256) {
    }

    /** More notes than a screen can show are not kept; the release page has the rest. */
    private static final int MOST_NOTES = 12;

    private final String version;
    private final Map<String, Entry> entries;
    private final List<String> notes;

    private Manifest(String version, Map<String, Entry> entries, List<String> notes) {
        this.version = version;
        this.entries = entries;
        this.notes = List.copyOf(notes);
    }

    /** @throws IllegalArgumentException if there is no {@code version} line */
    public static Manifest parse(String text) {
        String version = null;
        Map<String, Entry> entries = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            // Before the shapes below: a note is free text, and may happen to have their word count.
            if (line.startsWith("note ")) {
                if (notes.size() < MOST_NOTES) {
                    notes.add(line.substring(5).trim());
                }
                continue;
            }
            String[] words = line.split("\\s+");
            if (words.length == 2 && words[0].equals("version")) {
                version = words[1];
            } else if (words.length == 3 && isSha256(words[2]) && !words[1].contains("/")) {
                entries.put(words[0], new Entry(words[0], words[1], words[2].toLowerCase(java.util.Locale.ROOT)));
            }
        }
        if (version == null) {
            throw new IllegalArgumentException("update.txt names no version");
        }
        return new Manifest(version, entries, notes);
    }

    public String version() {
        return version;
    }

    /** What is new in this release, one line each, in the order the changelog lists them. */
    public List<String> notes() {
        return notes;
    }

    public Optional<Entry> entry(String platform) {
        return Optional.ofNullable(entries.get(platform));
    }

    private static boolean isSha256(String word) {
        return word.length() == 64 && word.chars().allMatch(c -> Character.digit(c, 16) >= 0);
    }
}
