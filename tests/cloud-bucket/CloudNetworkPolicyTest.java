package pro.veor.notes;

final class CloudNetworkPolicyTest {
    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args){
        for(int i=0;i<64;i++){
            boolean vpn=(i&1)!=0,internet=(i&2)!=0,validated=(i&4)!=0,captive=(i&8)!=0,
                unmetered=(i&16)!=0,notMetered=(i&32)!=0;
            boolean expected=false;
            if(!captive&&internet&&(!unmetered||notMetered)){
                if(vpn)expected=true;
                else if(validated)expected=true;
            }
            must(CloudNetworkPolicy.internetAllowed(vpn,internet,validated,captive,unmetered,notMetered)==expected,
                "Invalid capability decision "+i);
        }
        String wifi="wifi",cell="cell",vpn="vpn";
        must(CloudNetworkPolicy.selectJobRoute(wifi,vpn,true)==vpn,"VPN was bypassed in favor of scheduled Wi-Fi");
        must(CloudNetworkPolicy.selectJobRoute(cell,vpn,true)==vpn,"VPN was bypassed in favor of scheduled cell");
        must(CloudNetworkPolicy.selectJobRoute(wifi,wifi,false)==wifi,"default Wi-Fi rejected");
        must(CloudNetworkPolicy.selectJobRoute(cell,cell,false)==cell,"default cell rejected");
        must(CloudNetworkPolicy.selectJobRoute(wifi,cell,false)==null,"unexpected alternate direct route");
        must(CloudNetworkPolicy.selectJobRoute(wifi,null,false)==null,"disconnected app route accepted");
        must(CloudNetworkPolicy.selectJobRoute(null,vpn,true)==null,"unapproved job route accepted");
        System.out.println("PASS: 64 validated/VPN, captive and metering combinations; no underlying VPN route");
    }
}
