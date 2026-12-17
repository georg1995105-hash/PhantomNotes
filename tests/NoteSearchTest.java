package pro.veor.notes;

import java.util.Locale;

public final class NoteSearchTest {
    public static void main(String[] args) {
        Locale.setDefault(new Locale("tr","TR"));
        assert new NoteSearch("  отчет ").matches("ГОДОВОЙ ОТЧЁТ.pdf");
        assert new NoteSearch("ёлка").matches("Елка");
        assert new NoteSearch("INDEX").matches("https://example.com/index.html");
        assert new NoteSearch("%_").matches("100%_готово");
        assert !new NoteSearch("%_").matches("100% готово");
        assert !new NoteSearch("    ").matches("пример");
        assert !new NoteSearch("текст").matches(null);
        assert new NoteSearch("финиш").matches(new String(new char[4096])+"ФИНИШ");
        System.out.println("PASS Cyrillic, file names, URLs, literal symbols and long bodies");
    }
}
