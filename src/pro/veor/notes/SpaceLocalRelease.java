package pro.veor.notes;

import android.app.job.JobScheduler;
import android.content.Context;
import android.content.SharedPreferences;

/** Local-only Notes. Retire execution without touching saved cloud grants or copies. */
final class SpaceLocalRelease {
    static final boolean CLOUD_AVAILABLE=false;
    private static final String LOCAL_MODE="local-folders-release";
    private SpaceLocalRelease(){}

    static void prepare(SharedPreferences local){
        if(CLOUD_AVAILABLE||!local.getBoolean("cloud-only",false)||local.getBoolean(LOCAL_MODE,false))return;
        // Cloud enrolment may have created a dormant LAN group and enabled
        // broad discovery. Retain its identity/grants, but don't activate it.
        local.edit().putBoolean(LOCAL_MODE,true).putBoolean("on",false)
            .putBoolean("auto",false).putBoolean("auto-write",false).remove("auto-request").commit();
    }
    static boolean lanAllowed(SharedPreferences local){
        return !local.getString("code","").isEmpty()&&local.getBoolean("on",true)
            &&(CLOUD_AVAILABLE||!local.getBoolean("cloud-only",false)||local.getBoolean(LOCAL_MODE,false));
    }
    static void stopRetiredCloudJobs(Context app){
        if(CLOUD_AVAILABLE)return;
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        // Only the removed cloud JobService's persistent job IDs.
        for(int id:new int[]{0x4e434c31,0x4e434c32,0x4e434c33})
            try{scheduler.cancel(id);}catch(RuntimeException unavailable){}
    }
}
