package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.CloudAdmission;
import pro.veor.notes.cloudlab.CloudPackageRenewal;

/** Same scheduled run and assigned network as the archive. No background
 * worker, enrollment change, writer activation or expired privilege here. */
final class SpaceCloudPackageRenewal {
    private static final long MIN_GAP_MS=30L*60*1000;
    private SpaceCloudPackageRenewal(){}

    static SpacePackageEvidence.Admission maybe(Context app,SpaceCloudRuntime.Profile profile,SpaceCloudOwnership.Trust trust,
                                                 CloudAdmission.Proof proof,SpacePackageEvidence.Admission before,
                                                 SpaceCloudRuntime.Cancel cancel,BooleanSupplier time)throws IOException{
        long now=System.currentTimeMillis();
        if(!CloudPackageRenewal.dueAt(before.verified,now))return before;
        SpaceCloudConfig.State expected=SpaceCloudConfig.state(app);
        Network route=cancel.network;
        BooleanSupplier run=()->cancel.getAsBoolean()&&time.getAsBoolean()&&profile.generation.equals(expected.generation)&&
            SpaceCloudConfig.canAutomaticallyBatch(app,expected)&&SpaceCloudJobs.allowed(app,route,profile.unmetered);
        BooleanSupplier live=()->run.getAsBoolean()&&SpaceCloudOwnership.current(app,trust)&&SpacePackageEvidence.current(app,profile,before);
        if(route==null||!live.getAsBoolean()||!attempt(app,profile,now))return before;
        CloudPackageRenewal.Update fetched;
        try(CloudPackageRenewal renewal=CloudPackageRenewal.connect(before.verified,profile.accessKey,profile.secret,route.getSocketFactory(),
                                                                  name->Arrays.asList(route.getAllByName(name)),live)){
            if(renewal==null)return before;
            Runnable unwatch=cancel.watch(renewal::close);
            try{fetched=renewal.fetch(SpaceCloudEvidence.issuer());}
            finally{unwatch.run();}
        }catch(IOException unavailable){
            // A missing or invalid optional object is not new authorization
            // and cannot spoil the currently valid archive. Normal expiry
            // checks still deny the old permit at the very next access.
            cancel.throwIfCancelled();return before;
        }
        if(fetched==null||!live.getAsBoolean())return before;
        return SpacePackageEvidence.renewAutomatically(app,profile,trust,proof,before,fetched,run);
    }

    /** Persist before GET so process death/fast sync slices cannot loop on it.
     * Same-vault rate bound intentionally survives a successful renewal. */
    private static boolean attempt(Context app,SpaceCloudRuntime.Profile profile,long now){
        SharedPreferences state=app.getSharedPreferences("notes-cloud-package-lookup-"+profile.vaultId,Context.MODE_PRIVATE);
        long previous=state.getLong("attempt",-1);
        return (previous<0||now>=previous&&now-previous>=MIN_GAP_MS)&&state.edit().putLong("attempt",now).commit();
    }
}
