package pro.veor.notes;
public class VoiceDraftTest {public static void main(String[] args){VoiceDraft d=new VoiceDraft();
 d.partial("купить освежитель воздуха первым");d.userEdit("Купить освежитель воздуха — первое");d.partial("купить освежитель воздуха первым потом мыло");assert d.display().equals("Купить освежитель воздуха — первое потом мыло"):d.display();d.finish("купить освежитель воздуха первым потом мыло точка");assert d.display().equals("Купить освежитель воздуха — первое потом мыло."):d.display();
 d.partial("новая строка второе");assert d.display().equals("Купить освежитель воздуха — первое потом мыло.\nвторое"):d.display();d.userEdit("Мой исправленный текст");d.finish("новая строка второе");assert d.display().equals("Мой исправленный текст"):d.display();
 d.partial("запятая далее");assert d.display().equals("Мой исправленный текст, далее"):d.display();d.finish("запятая далее");
 d.reset();d.partial("привет точка как дела вопросительный знак");assert d.display().equals("привет. как дела?"):d.display();d.finish("привет точка как дела вопросительный знак");d.partial("точка зрения");assert d.display().endsWith("точка зрения"):d.display();
 d.reset();d.partial("один тире два двоеточие три точка с запятой четыре");assert d.display().equals("один — два: три; четыре"):d.display();d.userEdit("один — два: три; четыре! ");d.partial("один тире два двоеточие три точка с запятой четыре");assert d.display().equals("один — два: три; четыре! "):d.display();
 assert VoiceText.punctuation("привет точка. как дела вопросительный знак?").equals("привет. как дела?");
 assert VoiceText.punctuation("ПРИВЕТ ТОЧКА. Всё хорошо ВОПРОСИТЕЛЬНЫЙ ЗНАК?").equals("ПРИВЕТ. Всё хорошо?");
 assert VoiceText.punctuation("точка зрения и точка доступа").equals("точка зрения и точка доступа");
 assert VoiceText.punctuation("слово тире тире").equals("слово тире — ");
 System.out.println("Voice live editing and spoken punctuation checks passed");}}
