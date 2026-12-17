package pro.veor.notes;

import java.util.Locale;

/** Literal local search, independent of SQLite's ASCII-only LIKE folding. */
final class NoteSearch {
    private final String needle;
    private static String fold(String value) {
        return value.toLowerCase(Locale.ROOT).replace('ё','е');
    }
    NoteSearch(String query) { needle=fold(query.trim()); }
    boolean matches(String value) {
        return !needle.isEmpty() && value!=null && fold(value).contains(needle);
    }
}
