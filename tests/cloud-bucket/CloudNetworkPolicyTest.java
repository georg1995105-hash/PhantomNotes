package pro.veor.notes;

final class CloudNetworkPolicyTest {
    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args){
        for(int i=0;i<16;i++){
            boolean internet=(i&1)!=0,captive=(i&2)!=0,unmetered=(i&4)!=0,notMetered=(i&8)!=0;
            boolean expected=internet&&!captive&&(!unmetered||notMetered);
            must(CloudNetworkPolicy.cloudRouteAllowed(internet,captive,unmetered,notMetered)==expected,
                "Invalid capability decision "+i);
        }
        // The fixed-origin handshake is authoritative even when the Android test
        // service is inaccessible; an actual login portal is still ineligible.
        must(CloudNetworkPolicy.cloudRouteAllowed(true,false,false,true),"ordinary Internet rejected before contacting the cloud");
        must(!CloudNetworkPolicy.cloudRouteAllowed(true,true,false,true),"captive-portal route accepted");
        String wifi="wifi",cell="cell",vpn="vpn";
        must(CloudNetworkPolicy.selectJobRoute(wifi,vpn,true)==vpn,"VPN was bypassed in favor of scheduled Wi-Fi");
        must(CloudNetworkPolicy.selectJobRoute(cell,vpn,true)==vpn,"VPN was bypassed in favor of scheduled cell");
        must(CloudNetworkPolicy.selectJobRoute(wifi,wifi,false)==wifi,"default Wi-Fi rejected");
        must(CloudNetworkPolicy.selectJobRoute(cell,cell,false)==cell,"default cell rejected");
        must(CloudNetworkPolicy.selectJobRoute(wifi,cell,false)==null,"unexpected alternate direct route");
        must(CloudNetworkPolicy.selectJobRoute(wifi,null,false)==null,"disconnected app route accepted");
        must(CloudNetworkPolicy.selectJobRoute(null,vpn,true)==null,"unapproved job route accepted");
        System.out.println("PASS: 16 cloud capability combinations; captive and metered controls; no underlying VPN route");
    }
}
