package pro.veor.notes;

import pro.veor.notes.cloudlab.CloudDiagnostic;
import pro.veor.notes.cloudlab.CloudTransport;

/** Plain text built only from the closed request diagnostic, never server text. */
final class SpaceCloudNote {
    static String confirmed(String text,long bytes){
        if(bytes<=0)return text;
        return (text.isEmpty()?"":text+"\n")+"Сверено после записи за этот проход: "+
            (bytes<1024?bytes+" Б":bytes/1024+" КиБ")+" (блоки копии, до публикации)";
    }
    static String describe(CloudDiagnostic.Sample snapshot,CloudTransport.TimeoutKind timeout,boolean live){
        String operation;
        switch(snapshot.operation){
            case UPLOAD:operation=snapshot.object==CloudDiagnostic.ObjectKind.DATA?"запись блока копии (PUT)":
                snapshot.object==CloudDiagnostic.ObjectKind.INDEX?"публикация списка (PUT)":"запись описания (PUT)";break;
            case VERIFY_PACK:operation="чтение или сверка блока (GET)";break;
            case LIST:operation="список файлов";break;
            case GET_RANGE:operation="чтение части";break;
            default:operation=snapshot.object==CloudDiagnostic.ObjectKind.INDEX?"чтение списка (GET)":
                snapshot.object==CloudDiagnostic.ObjectKind.METADATA?"чтение описания (GET)":"чтение";
        }
        String step;
        switch(snapshot.stage){
            case DNS:step="поиск адреса (DNS)";break;
            case CONNECT:step="соединение";break;
            case TLS:step="защищённое соединение (TLS)";break;
            case HEADERS:step="отправка заголовков";break;
            case SEND:step="передача данных";break;
            case RESPONSE:step="ожидание ответа";break;
            case REDIRECT:step="переход на CDN";break;
            case RECEIVE:step="чтение ответа";break;
            default:step="перед отправкой запроса";
        }
        String text=snapshot.target+" · "+operation+" · "+step;
        if(snapshot.http!=0)return text+" · HTTP "+snapshot.http;
        if(timeout!=null)text+=timeout==CloudTransport.TimeoutKind.IO_STALL?" · время ожидания истекло":
            " · исчерпано время запроса";
        if(live&&(snapshot.stage==CloudDiagnostic.Stage.SEND||snapshot.stage==CloudDiagnostic.Stage.RECEIVE)){
            if(snapshot.bytes>=1024)text+="\n"+(snapshot.stage==CloudDiagnostic.Stage.SEND?
                "Принято для отправки (не подтверждено): ":"Прочитано приложением: ")+(snapshot.bytes/1024)+" КиБ";
            if(snapshot.quietSeconds>=5)text+="\nНа этом этапе без новых данных: "+snapshot.quietSeconds+" с";
        }
        return text;
    }
}
