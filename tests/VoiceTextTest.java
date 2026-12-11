package pro.veor.notes;
public class VoiceTextTest {public static void main(String[] args){
 assert VoiceText.merge("Сегодня надо проверить сервер","надо проверить сервер и обновить бота").equals("Сегодня надо проверить сервер и обновить бота");
 assert VoiceText.merge("Да да да","да").equals("Да да да да");
 assert VoiceText.merge("Это мой текст","Это мой текст").equals("Это мой текст");
 assert VoiceText.merge("","Привет").equals("Привет");
 for(String phrase:new String[]{"Я спустился вниз за посылкой","Я смотрю вниз с балкона",
   "Здесь нужна запятая","В этом предложении пропущено тире","12.12.2026","192.168.0.1",
   "вопрос про «точка»","версия 6.3.1"})
  assert VoiceText.punctuation(phrase).equals(phrase):VoiceText.punctuation(phrase);
 check("сайт пример точка ру","сайт пример.ru");
 check("версия шесть точка три","версия 6.3");
 check("версия один точка двадцать один точка два","версия 1.21.2");
 check("дата 03 точка 02 точка 2026","дата 03.02.2026");
 check("адрес 192 точка 168 точка ноль точка один","адрес 192.168.0.1");
 check("цена три запятая пять рубля","цена 3,5 рубля");
 assert VoiceCommands.parse("удали последнее предложение?!")==null;
 System.out.println("Voice transcript boundary tests passed");}
 private static void check(String spoken,String expected){
  VoiceDraft draft=new VoiceDraft();
  draft.finish(spoken);
  assert draft.display().equals(expected):draft.display();
 }
}
