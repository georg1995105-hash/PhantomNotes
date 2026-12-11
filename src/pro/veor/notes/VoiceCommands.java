package pro.veor.notes;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only complete, explicitly supported spoken commands can change existing draft text. */
final class VoiceCommands {
    private static final String WORD = "[\\p{L}\\p{N}]+(?:[-‐‑][\\p{L}\\p{N}]+)*";
    private static final int CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern REPLACE = Pattern.compile("^(исправь|замени) (" + WORD + ") на (" + WORD + ")$", CASE);
    private static final Pattern LAST_WORD = Pattern.compile("^(исправь|замени) последнее слово на (" + WORD + ")$", CASE);
    private static final Pattern LITERAL = Pattern.compile("^дословно(?:\\s+)(.+)$", Pattern.DOTALL | CASE);
    private static final String[] NUMBERS = {"ноль","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать","двадцать"};

    static final class Command {
        final int type;
        final String from, to;
        Command(int type, String from, String to) { this.type = type; this.from = from; this.to = to; }
    }
    static final int REPLACE_WORD = 1, REPLACE_LAST_WORD = 2, DELETE_LAST_SENTENCE = 3, UNDO = 4;

    static String literal(String phrase) {
        Matcher m = LITERAL.matcher(phrase.trim());
        if (m.matches() && parse(m.group(1)) != null) return m.group(1);
        return null;
    }

    static Command parse(String phrase) {
        String input = phrase.trim().replaceAll("[ \\t]+", " ");
        if (input.indexOf('?') >= 0) return null; // A question is ordinary dictation, not an imperative.
        while (!input.isEmpty() && ".!?".indexOf(input.charAt(input.length() - 1)) >= 0)
            input = input.substring(0, input.length() - 1).trim();
        // Keep original command arguments' casing, but match Russian keywords case-insensitively.
        String normalized = input.toLowerCase(Locale.ROOT);
        if (normalized.equals("удали последнее предложение")) return new Command(DELETE_LAST_SENTENCE, "", "");
        if (normalized.equals("отмени исправление")) return new Command(UNDO, "", "");
        Matcher replace = REPLACE.matcher(input);
        if (replace.matches()) return new Command(REPLACE_WORD, replace.group(2), replace.group(3));
        Matcher last = LAST_WORD.matcher(input);
        if (last.matches()) return new Command(REPLACE_LAST_WORD, "", last.group(2));
        return null;
    }

    /** Replace the last complete occurrence, not substrings inside other words. */
    static String replace(String text, Command command) {
        Matcher words = Pattern.compile(WORD).matcher(text);
        int begin = -1, end = -1;
        while (words.find()) {
            String word = words.group();
            if (command.type == REPLACE_LAST_WORD || sameWord(word, command.from)) {
                begin = words.start(); end = words.end();
            }
        }
        if (begin < 0) return null;
        String old = text.substring(begin, end), replacement = command.to;
        if (old.matches("[0-9]+") && number(replacement) >= 0) replacement = Integer.toString(number(replacement));
        else if (number(old) >= 0 && !old.matches("[0-9]+") && replacement.matches("[0-9]+")
                && number(replacement) >= 0 && number(replacement) < NUMBERS.length) replacement = NUMBERS[number(replacement)];
        if (!old.isEmpty() && Character.isUpperCase(old.codePointAt(0)) && !replacement.isEmpty()) {
            int c = replacement.codePointAt(0);
            replacement = new String(Character.toChars(Character.toUpperCase(c))) + replacement.substring(Character.charCount(c));
        }
        if (old.equals(replacement)) return null;
        return text.substring(0, begin) + replacement + text.substring(end);
    }

    private static boolean sameWord(String a, String b) {
        if (a.equalsIgnoreCase(b)) return true;
        int x = number(a), y = number(b);
        return x >= 0 && x == y;
    }

    private static int number(String word) {
        String lower = word.toLowerCase(Locale.ROOT);
        for (int n = 0; n < NUMBERS.length; n++) if (NUMBERS[n].equals(lower)) return n;
        if ("одна".equals(lower)) return 1;
        if ("две".equals(lower)) return 2;
        try { return lower.matches("[0-9]{1,2}") ? Integer.parseInt(lower) : -1; }
        catch (NumberFormatException e) { return -1; }
    }

    private static boolean sentenceEnd(char c) { return c == '.' || c == '!' || c == '?' || c == '…'; }
    private static boolean closing(char c) { return c == '»' || c == '"' || c == '”' || c == ')' || c == ']'; }

    /** Remove the last sentence (or last unfinished sentence), including its separator. */
    static String deleteLastSentence(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (end == 0) return null;
        int scan = end;
        // Exclude terminal punctuation/quotes of the sentence to remove.
        while (scan > 0 && (sentenceEnd(text.charAt(scan - 1)) || closing(text.charAt(scan - 1)))) scan--;
        for (int i = scan - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == '\n') return trimTrailing(text.substring(0, i));
            if (!sentenceEnd(c)) continue;
            int next = i + 1;
            while (next < end && (closing(text.charAt(next)) || sentenceEnd(text.charAt(next)))) next++;
            if (next >= end || !Character.isWhitespace(text.charAt(next))) continue;
            if (c == '.' && listMarker(text, i)) continue;
            return trimTrailing(text.substring(0, next));
        }
        return "";
    }

    private static boolean listMarker(String text, int dot) {
        int begin = dot;
        while (begin > 0 && Character.isDigit(text.charAt(begin - 1))) begin--;
        if (begin == dot || dot - begin > 3) return false;
        while (begin > 0 && (text.charAt(begin - 1) == ' ' || text.charAt(begin - 1) == '\t')) begin--;
        return begin == 0 || text.charAt(begin - 1) == '\n';
    }

    private static String trimTrailing(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }
}
