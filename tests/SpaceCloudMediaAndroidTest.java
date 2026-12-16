package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Bundle;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import pro.veor.notes.cloudlab.*;

/** Android's actual MP4 extractor, one disposable process, no network permission. */
public final class SpaceCloudMediaAndroidTest extends Instrumentation {
    private static final String VAULT="88998899889988998899889988998899";
    private static final String PHONE="22112211221122112211221122112211";
    private static final String FILE="fixture_video";
    private static final String PHOTO="fixture_photo", PDF="fixture_pdf";
    private static final Uri TARGET=Uri.parse("content://pro.veor.notes.cloudmediafixture.output/chosen");
    private static final String TARGET_FILE="explicit-cloud-export.bin";
    private boolean wrongDigest;
    private static final java.util.concurrent.atomic.AtomicInteger destinationOpens=new java.util.concurrent.atomic.AtomicInteger();
    /** Test-only stand-in for an explicit Android DocumentsUI selection. */
    public static final class Destination extends ContentProvider {
        @Override public boolean onCreate(){return true;}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            if(!TARGET.equals(uri)||!"wt".equals(mode))throw new FileNotFoundException();
            destinationOpens.incrementAndGet();
            return ParcelFileDescriptor.open(new File(getContext().getCacheDir(),TARGET_FILE),
                ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_TRUNCATE);
        }
        @Override public String getType(Uri uri){return "application/pdf";}
        @Override public Cursor query(Uri u,String[] p,String w,String[] a,String o){return null;}
        @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
        @Override public int update(Uri u,ContentValues v,String w,String[] a){throw new UnsupportedOperationException();}
        @Override public int delete(Uri u,String w,String[] a){throw new UnsupportedOperationException();}
    }
    private static final long MIB=1024L*1024L;
    private static void require(boolean passed,String failure){if(!passed)throw new AssertionError(failure);}
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            proof();
            out.putString("stream","\nPASS Android MediaExtractor first sample and seek after original removed and bounded writer restart\n");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            out.putString("stream","\nFAIL Android cloud media: "+failure+"\n");
            finish(Activity.RESULT_CANCELED,out);
        }
    }

    private static final class TestStore implements PackedFiles.Store,CloudIndex.Store {
        private final Map<String,byte[]> encrypted=new HashMap<>();
        boolean writer=true;
        boolean online=true;
        CloudLedger quota;
        long delivered;
        @Override public synchronized byte[] get(String object,int max)throws IOException{
            byte[] present=encrypted.get(object);
            if(!online||present!=null&&present.length>max)throw new IOException("Synthetic GET bound");
            if(present==null)return null;
            if(!writer)delivered+=present.length;
            return present.clone();
        }
        @Override public synchronized byte[] range(String object,long offset,int count,long total)throws IOException{
            byte[] present=encrypted.get(object);
            if(!online||present==null||present.length!=total||offset<0||count<=0||offset+count>total)
                throw new IOException("Synthetic Range bound");
            if(!writer)delivered+=count;
            return Arrays.copyOfRange(present,(int)offset,(int)offset+count);
        }
        @Override public synchronized void put(String object,byte[] ciphertext)throws IOException{
            if(!online||!writer||quota==null)throw new IOException("Viewer cannot write");
            quota.reserve(object,ciphertext.length);
            byte[] old=encrypted.putIfAbsent(object,ciphertext.clone());
            if(old!=null&&!Arrays.equals(old,ciphertext))throw new IOException("Unexpected replacement");
        }
        @Override public synchronized List<String> list(String prefix,int max)throws IOException{
            if(!online)throw new IOException("No synthetic internet");
            List<String> match=new ArrayList<>();
            for(String key:encrypted.keySet())if(key.startsWith(prefix)){
                if(match.size()>=max)throw new IOException("Synthetic list bound");
                match.add(key);
            }
            return match;
        }
    }

    private static PackedFiles.Source memorySource(byte[] bytes){
        return new PackedFiles.Source(){
            @Override public InputStream open(){return new ByteArrayInputStream(bytes);}
            @Override public byte[] read(long offset,int count){
                return Arrays.copyOfRange(bytes,(int)offset,(int)offset+count);
            }
        };
    }
    private static byte[] photo()throws IOException{
        Bitmap image=Bitmap.createBitmap(96,64,Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.BLUE);
        try(ByteArrayOutputStream data=new ByteArrayOutputStream()){
            require(image.compress(Bitmap.CompressFormat.JPEG,96,data),"cannot create synthetic JPEG");
            return data.toByteArray();
        }finally{image.recycle();}
    }
    private static byte[] pdf()throws IOException{
        PdfDocument doc=new PdfDocument();
        try(ByteArrayOutputStream data=new ByteArrayOutputStream()){
            PdfDocument.Page page=doc.startPage(new PdfDocument.PageInfo.Builder(132,168,1).create());
            Paint paint=new Paint();
            paint.setColor(Color.RED);
            page.getCanvas().drawRect(10,12,122,156,paint);
            doc.finishPage(page);
            doc.writeTo(data);
            return data.toByteArray();
        }finally{doc.close();}
    }
    private SpaceFile restored(CloudIndex.Row row,PackedFiles.FileVersion version,PackedFiles reader,TestStore store){
        SpaceCloudCatalog.Read remote=new SpaceCloudCatalog.Read(){
            @Override public String token(){return "synthetic:"+version.sha256();}
            @Override public boolean current(){return true;}
            @Override public boolean online(){return store.online;}
            @Override public byte[] expectedHash(){
                String hex=version.sha256();byte[] raw=new byte[hex.length()/2];
                if(wrongDigest)return raw;
                for(int i=0;i<raw.length;i++)raw[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
                return raw;
            }
            @Override public byte[] read(long offset,int count)throws IOException{
                return reader.read(version,offset,count,this::online);
            }
        };
        return SpaceFile.cloud(row.id,PHONE,row.name,row.mime,row.path,row.size,row.date,false,remote);
    }
    private void proof()throws Exception{
        Context c=getTargetContext();
        require("pro.veor.notes.cloudmediafixture".equals(c.getPackageName()),"not a disposable fixture");
        require(c.checkSelfPermission(android.Manifest.permission.INTERNET)!=0,"fixture must not have internet");
        final byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);
        final TestStore store=new TestStore();
        final File original=new File(c.getCacheDir(),"fixture-writer-original.mp4");
        try {
            try(InputStream asset=c.getAssets().open("SpaceFixtureTail.mp4");FileOutputStream out=new FileOutputStream(original)){
                byte[] chunk=new byte[128*1024];
                for(int n;(n=asset.read(chunk))!=-1;)out.write(chunk,0,n);
            }
            final long size=original.length();
            require(size>=64*MIB&&size<120*MIB,"large fixture missing or too large");
            try{
                SpaceLocal.read(null,null,0,PackedFiles.BLOCK);
                throw new AssertionError("ordinary storage unexpectedly accepts a cloud-sized block");
            }catch(IOException expected){
                require("Invalid range".equals(expected.getMessage()),"ordinary storage guard changed");
            }
            final java.util.concurrent.atomic.AtomicInteger protectedReads=new java.util.concurrent.atomic.AtomicInteger();
            PackedFiles.Source writerSource=new PackedFiles.Source(){
                @Override public InputStream open()throws IOException{return new FileInputStream(original);}
                @Override public byte[] read(long offset,int count)throws IOException{
                    return SpaceFiles.readCloudBlock(offset,count,()->true,(position,length)->{
                        require(length>0&&length<=SpaceLocal.READ_MAX,"cloud bypassed protected slice cap");
                        protectedReads.incrementAndGet();
                        try(RandomAccessFile r=new RandomAccessFile(original,"r")){
                            r.seek(position);byte[] result=new byte[length];r.readFully(result);return result;
                        }
                    });
                }
            };
            KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair signing=generator.generateKeyPair();
            KeyPair administrator=generator.generateKeyPair();
            long quota=256*MIB;
            byte[] roster=CloudRoster.sign(VAULT,1,quota,Collections.singletonList(
                new CloudRoster.Member(PHONE,"Fixture source",signing.getPublic(),quota)),administrator.getPrivate());
            CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,administrator.getPublic(),roster);
            File custody=new File(c.getNoBackupFilesDir(),"fixture-writer");
            require(custody.mkdirs(),"fixture already touched");
            File ledgerPath=new File(custody,"budget.bin");
            File milestones=new File(custody,"heads.bin"),queue=new File(custody,"queue");
            CloudWriter.Result published=null;
            byte[] photo=photo(),pdf=pdf();
            List<CloudBatch.FileEntry> fixture=Arrays.asList(
                new CloudBatch.FileEntry(FILE,"Большое видео.mp4","video/mp4","DCIM/Камера",size,42),
                new CloudBatch.FileEntry(PHOTO,"Новая фотография.jpg","image/jpeg","DCIM/Камера",photo.length,43),
                new CloudBatch.FileEntry(PDF,"Новый документ.pdf","application/pdf","Документы",pdf.length,44));
            for(int turn=0;turn<24;turn++){
                // Fresh Android-side workers exercise directory fsync, atomic receipt
                // writes and independent ledger acquisition at each work boundary.
                try(CloudLedger ledger=new CloudLedger(ledgerPath,quota,turn==0)){
                    store.quota=ledger;
                    CloudWriter writer=new CloudWriter(queue.toPath(),PHONE,signing,trust,seed,new PackedFiles(VAULT,seed,store),
                       new CloudIndex(VAULT,seed,store),CloudMilestones.admitted(milestones.toPath(),trust,turn==0));
                    CloudWriter.Result work=writer.step(fixture,id->PDF.equals(id)?memorySource(pdf):PHOTO.equals(id)?memorySource(photo):writerSource,1,2,()->true,()->true);
                    if(work.complete){published=work;break;}
                    require(store.list("space-v1/"+VAULT+"/catalog/",16).isEmpty(),"incomplete job published");
                }finally{store.quota=null;}
            }
            require(published!=null&&published.verified!=null&&published.verified.rows.size()==fixture.size(),"bounded Android writer did not finish");
            require(protectedReads.get()>=2*((size+SpaceLocal.READ_MAX-1)/SpaceLocal.READ_MAX),
                "hash and upload did not both use protected storage slices");
            require(original.delete()&&!original.exists(),"synthetic writer original still accessible");
            store.writer=false;

            // Restore this viewer from the owner's trusted signer only. No local note data,
            // previously cached copy, online peer or outbound credentials are present.
            CloudIndex incoming=new CloudIndex(VAULT,seed,store);
            CloudIndex.Checkpoint expected=new CloudIndex.Checkpoint(published.verified.sequence,published.verified.object);
            CloudIndex.Head newest=incoming.latest(PHONE,signing.getPublic(),expected,()->true);
            require(newest.rows.size()==fixture.size(),"missing restored catalog");
            PackedFiles reader=new PackedFiles(VAULT,seed,store);
            List<SpaceFile> rows=new ArrayList<>();
            for(CloudIndex.Row row:newest.rows){
                rows.add(restored(row,reader.decode(incoming.readDescriptor(row,()->true)),reader,store));
            }
            SpaceHub hub=SpaceHub.get(c);
            hub.change(SpaceCode.fresh());
            hub.cloud.publish(new Object(),rows,Collections.singletonMap(PHONE,"Fixture source off"));
            SpaceFile shown=hub.lookup(PHONE,FILE);
            require(shown!=null&&!shown.local&&!hub.cached(shown)&&!hub.online(PHONE)&&hub.available(shown),"cloud-only route not admitted");
            final long baseline=store.delivered;
            ByteBuffer packet=ByteBuffer.allocate(1024*1024);
            try(MediaDataSource source=shown.source(c)){
                MediaExtractor extractor=new MediaExtractor();
                try{
                    extractor.setDataSource(source);
                    long duration=0;
                    for(int i=0;i<extractor.getTrackCount();i++){
                        MediaFormat format=extractor.getTrackFormat(i);
                        String mime=format.getString(MediaFormat.KEY_MIME);
                        if(mime!=null&&mime.startsWith("video/")){
                            extractor.selectTrack(i);
                            duration=format.getLong(MediaFormat.KEY_DURATION);
                            break;
                        }
                    }
                    require(duration>10_000_000L,"could not load actual MP4 video track");
                    require(extractor.readSampleData(packet,0)>0,"initial video sample missing");
                    long target=Math.max(0,duration-3_000_000L);
                    extractor.seekTo(target,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    require(extractor.getSampleTime()>target-2_000_000L,"seek was not near tail");
                    packet.clear();
                    require(extractor.readSampleData(packet,0)>0,"seek sample missing");
                }finally{extractor.release();}
            }
            final long egress=store.delivered-baseline;
            require(egress>0&&egress<=16*MIB,"full asset fetched on preview/seek: "+egress);
            System.out.println("Android MP4 fixture bytes="+size+" initial+seek ciphertext bytes="+egress);
            SpaceFile image=hub.lookup(PHONE,PHOTO),document=hub.lookup(PHONE,PDF);
            require(image!=null&&document!=null&&!hub.cached(image)&&!hub.cached(document),"view already held originals");
            SpacePageViewer.Result rendered=SpacePageViewer.read(c,image,false,false,0);
            try{
                require(rendered.image.getWidth()==96&&rendered.image.getHeight()==64,"photo resolution changed");
                int pixel=rendered.image.getPixel(48,32);
                require(Color.blue(pixel)>245&&Color.red(pixel)<15,"first cloud JPEG did not render");
            }finally{rendered.image.recycle();}
            SpacePageViewer.Result page=SpacePageViewer.read(c,document,true,false,0);
            try{
                int center=page.image.getPixel(page.image.getWidth()/2,page.image.getHeight()/2);
                require(page.pages==1&&Color.red(center)>245&&Color.green(center)<20,"first cloud PDF did not render");
            }finally{page.image.recycle();}
            // The same Android proxy as an approved external VIEW/share consumes.
            ByteArrayOutputStream shared=new ByteArrayOutputStream();
            try(InputStream stream=new ParcelFileDescriptor.AutoCloseInputStream(SpaceExportProvider.proxy(c,document))){
                SpaceFiles.copy(stream,shared,document.size);
            }
            require(Arrays.equals(shared.toByteArray(),pdf),"external proxy modified PDF");
            File chosen=new File(c.getCacheDir(),TARGET_FILE);
            try{
                byte[] sentinel={17,34,51};
                java.nio.file.Files.write(chosen.toPath(),sentinel);
                final long before=store.delivered;
                final int beforeOpen=destinationOpens.get();
                wrongDigest=true;
                try{SpaceFiles.saveCloud(c,document,TARGET);throw new AssertionError("bad SHA allowed export");}
                catch(IOException refused){}
                require(store.delivered-before>=pdf.length&&destinationOpens.get()==beforeOpen,"failed export didn't verify all bytes or opened destination");
                require(Arrays.equals(java.nio.file.Files.readAllBytes(chosen.toPath()),sentinel),"unverified bytes damaged destination");
                wrongDigest=false;
                SpaceFiles.saveCloud(c,document,TARGET);
                require(destinationOpens.get()==beforeOpen+1,"export did not open only chosen document exactly once");
                require(Arrays.equals(java.nio.file.Files.readAllBytes(chosen.toPath()),pdf),"SAF-compatible export changed bytes");
                File cache=new File(c.getCacheDir(),"verified-cloud-exports-v1");
                String[] pending=cache.list((dir,name)->name.startsWith("notes-cloud-save-"));
                require(pending!=null&&pending.length==0,"export left behind private staging");
                File orphan=new File(cache,"notes-cloud-save-stale-fixture.part"),independent=new File(cache,"untouched.tmp");
                java.nio.file.Files.write(orphan.toPath(),sentinel);
                java.nio.file.Files.write(independent.toPath(),sentinel);
                SpaceFiles.pruneInactiveCloudSaves(c);
                require(!orphan.exists()&&independent.exists(),"startup cleanup removed the wrong scope");
                independent.delete();
            }finally{chosen.delete();}
            System.out.println("PASS first cloud JPEG/PDF native render; proxy copy; checked export; failed export preserved destination");
            store.online=false;
            require(!hub.available(shown),"no internet incorrectly marked as available");
        }finally{
            original.delete();
            Arrays.fill(seed,(byte)0);
        }
    }
}
