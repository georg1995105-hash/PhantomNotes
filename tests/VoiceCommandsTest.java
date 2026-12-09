package pro.veor.notes;

public final class VoiceCommandsTest {
    private static void eq(VoiceDraft draft, String expected) {
        assert expected.equals(draft.display()) : "Expected [" + expected + "], got [" + draft.display() + "]";
    }

    public static void main(String[] args) {
        VoiceDraft d = new VoiceDraft();
        d.finish("Завтра в пять часов встреча");
        d.partial("исправь пять на семь");
        // A provisional recognition may be displayed, but must never apply the edit.
        assert d.display().startsWith("Завтра в пять часов встреча");
        d.partial("исправь пять на семь часов сказал он");
        d.finish("исправь пять на семь часов сказал он");
        eq(d, "Завтра в пять часов встреча исправь пять на семь часов сказал он");

        d.reset();
        d.finish("Завтра в пять часов встреча");
        assert "Текст исправлен".equals(d.finish("Исправь пять на семь."));
        eq(d, "Завтра в семь часов встреча");
        d.finish("после обеда");
        assert "Исправление отменено".equals(d.finish("Отмени исправление"));
        eq(d, "Завтра в пять часов встреча после обеда");
        d.finish("исправь пять на семь", false);
        eq(d, "Завтра в пять часов встреча после обеда исправь пять на семь");
        d.partial("удали последнее предложение");
        d.finish("", true);
        eq(d, "Завтра в пять часов встреча после обеда исправь пять на семь удали последнее предложение");

        d.reset();
        d.finish("в 5 часов");
        d.finish("исправь пять на семь");
        eq(d, "в 7 часов");
        d.finish("замени 7 на 9");
        eq(d, "в 9 часов");
        d.finish("замени последнее слово на минут");
        eq(d, "в 9 минут");

        d.reset();
        d.finish("Пять плюс пять");
        d.finish("исправь пять на семь");
        eq(d, "Пять плюс семь");
        d.finish("исправь пять на три");
        eq(d, "Три плюс семь");

        d.reset();
        d.finish("пятница не пятьдесят");
        assert "Не найден текст для исправления".equals(d.finish("исправь пять на семь"));
        eq(d, "пятница не пятьдесят");

        d.reset();
        d.finish("Первая встреча. Вторая встреча?");
        d.finish("удали последнее предложение");
        eq(d, "Первая встреча.");
        d.finish("отмени исправление");
        eq(d, "Первая встреча. Вторая встреча?");
        d.finish("удали последнее предложение");
        d.finish("удали последнее предложение");
        eq(d, "");
        d.finish("отмени исправление");
        eq(d, "Первая встреча.");

        d.reset();
        d.finish("1. хлеб вниз 2. молоко");
        d.finish("удали последнее предложение");
        eq(d, "1. хлеб");
        d.finish("отмени исправление");
        eq(d, "1. хлеб\n2. молоко");
        d.finish("дословно удали последнее предложение");
        assert d.display().endsWith("удали последнее предложение");

        d.reset();
        d.finish("Это 1.2 версии. Последняя фраза");
        d.finish("удали последнее предложение");
        eq(d, "Это 1.2 версии.");

        d.reset();
        d.finish("Старый текст");
        d.partial("исправь текст на план");
        d.userEdit("Я вручную изменил черновик");
        d.finish("исправь текст на план");
        eq(d, "Я вручную изменил черновик");
        d.finish("отмени исправление");
        eq(d, "Я вручную изменил черновик");

        d.reset();
        d.finish("Вопрос");
        d.finish("удали последнее предложение?");
        eq(d, "Вопрос удали последнее предложение?");
        d.finish("дословно повторяю");
        eq(d, "Вопрос удали последнее предложение? дословно повторяю");

        d.reset();
        // With no pre-existing draft, an otherwise command-shaped utterance is ordinary text.
        d.finish("исправь пять на семь");
        eq(d, "исправь пять на семь");
        System.out.println("Confirmed Russian voice correction, deletion, undo, and literal speech checks passed");
    }
}
