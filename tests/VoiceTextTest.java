package pro.veor.notes;
public class VoiceTextTest {public static void main(String[] args){
 assert VoiceText.merge("Сегодня надо проверить сервер","надо проверить сервер и обновить бота").equals("Сегодня надо проверить сервер и обновить бота");
 assert VoiceText.merge("Да да да","да").equals("Да да да да");
 assert VoiceText.merge("Это мой текст","Это мой текст").equals("Это мой текст");
 assert VoiceText.merge("","Привет").equals("Привет");
 System.out.println("Voice transcript boundary tests passed");}}
