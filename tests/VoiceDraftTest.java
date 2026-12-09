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
 d.reset();d.partial("один точка купить хлеб вниз два точка купить молоко вниз три точка чай");assert d.display().equals("1. купить хлеб\n2. купить молоко\n3. чай"):d.display();
 d.reset();d.finish("один");d.finish("точка");d.finish("хлеб");d.finish("вниз");d.finish("два");d.finish("точка");d.finish("молоко");assert d.display().equals("1. хлеб\n2. молоко"):d.display();
 assert VoiceText.punctuation("Двадцать один точка дело").equals("21. дело");assert VoiceText.punctuation("Один. дело вниз Два. другое").equals("1. дело\n2. другое");assert VoiceText.punctuation("у меня один кот").equals("у меня один кот");
 System.out.println("Voice live editing and spoken punctuation checks passed");}}
