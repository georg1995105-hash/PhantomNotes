package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudPackages.require;

/** The verified readers' procedural keys are never sent as raw paths.
 * Each matches one authenticated format, object kind and ciphertext digest. */
final class CloudPackageStore implements BundleSegmentedV3.Store {
    interface RangeClient {CloudPackageTransport open(BooleanSupplier current)throws IOException;}
    final CloudPackages.Permit permit;
    final CloudPackages.Format format;
    final CloudPackageTransport transport;
    private final RangeClient ranges;
    private final CloudOutbox staged;
    private final BundleOpaqueTableV3.Backend identity=BundleOpaqueTableV3.Backend.fixture();
    private final String base,segmented,opaque;
    CloudPackageStore(CloudPackages.Permit permit,CloudPackages.Format format,CloudPackageTransport transport,RangeClient ranges)throws IOException{
        this(permit,format,transport,ranges,null);
    }
    CloudPackageStore(CloudPackages.Permit permit,CloudPackages.Format format,CloudPackageTransport transport,
                      RangeClient ranges,CloudOutbox staged)throws IOException{
        this.staged=staged;
        require(permit!=null&&format!=null&&transport!=null&&(permit.formats&format.flag)!=0);
        this.permit=permit;this.format=format;this.transport=transport;this.ranges=ranges;
        base=permit.provider.vault+"/"+permit.author+"/e"+permit.epoch+"/";
        opaque="proto-v3-opaque/"+base;segmented="proto-v3-segmented/"+base;
    }
    @Override public BundleOpaqueTableV3.Backend backend(){return identity;}
    @Override public String fixtureIdentity(){
        return "hf/"+PackedFiles.hex(PackedFiles.hash(PackedFiles.text(HfScope.origin(permit.provider.namespace)+permit.provider.bucket)));
    }
    private CloudPackages.Address address(String key)throws IOException{
        require(key!=null&&key.length()<=320);
        boolean directory=key.startsWith(opaque+"page/")||key.startsWith(opaque+"fence/");
        String prefix=directory||format==CloudPackages.Format.GROUPED?opaque:segmented;
        require(key.startsWith(prefix));
        String[] parts=key.substring(prefix.length()).split("/",-1);
        require(parts.length==2);
        for(CloudPackages.Kind kind:CloudPackages.Kind.values())if(kind.path.equals(parts[0])){
            require(directory==(kind==CloudPackages.Kind.PAGE||kind==CloudPackages.Kind.FENCE));
            return permit.object(format,kind,parts[1]);
        }
        throw new IOException("Package scope not admitted");
    }
    @Override public String reservationKey(String exact)throws IOException{return address(exact).budgetKey();}
    @Override public byte[] get(String exact,int max)throws IOException{return transport.readStored(address(exact),max);}
    @Override public void putIfAbsent(String exact,byte[] encrypted)throws IOException{transport.stageConditional(address(exact),encrypted);}
    @Override public void admit(String exact,byte[] encrypted,BooleanSupplier live)throws IOException{
        require(staged!=null);
        CloudIndex.guard(live);transport.admit(address(exact),encrypted);CloudIndex.guard(live);
    }
    /** Persist random salts, signatures and encrypted pages before first PUT.
     * The same job + the exact same authenticated input gets identical bytes
     * after a process death, even for randomized AEAD and ECDSA. */
    @Override public byte[] stable(String domain,byte[] identity,BundleOpaqueDirectoryV3.Seal factory)throws IOException{
        require(staged!=null&&permit.canWrite());
        String key="item-"+PackedFiles.hex(PackedFiles.hash(PackedFiles.text(
            "package-v3/"+format.path+"/"+domain+"/"+PackedFiles.hex(PackedFiles.hash(identity)))));
        byte[] previous=staged.load(key);
        if(previous!=null)return previous;
        byte[] created=factory.create();staged.save(key,created);return created;
    }
    @Override public BundleOpaqueTableV3.RangeLease openRange(BundleOpaqueTableV3.Target target,BooleanSupplier live)throws IOException{
        require(ranges!=null&&target!=null&&target.backend==identity&&live!=null);
        CloudIndex.guard(live);
        CloudPackages.Address packet=address(target.packet);
        require(packet.kind==CloudPackages.Kind.PACK);
        // Every selected frame has its own cancel handle; never cancel the
        // directory's client or a second media session.
        CloudPackageTransport route=ranges.open(live);
        require(route!=null);
        return new BundleOpaqueTableV3.RangeLease(identity,target){
            @Override byte[] readExact()throws IOException{
                CloudIndex.guard(live);
                return route.readFrame(packet,target.offset,target.length,target.total);
            }
            @Override public void close(){route.close();}
        };
    }
}
