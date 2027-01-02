package lab;
import android.app.admin.DevicePolicyManager;
import android.content.*;
import android.net.*;
import android.os.Bundle;
import android.util.Log;
import android.net.nsd.*;
import java.net.*;
public class A extends android.app.Activity {
 static void log(String s){Log.i("Proof",s);}
 protected void onCreate(Bundle b){
  super.onCreate(b);
  String op=getIntent().getStringExtra("op");
  log("start "+getPackageName()+" uid="+android.os.Process.myUid()+" op="+op);
  if(op==null)return;
  if(op.equals("id")){
   log("reply "+getContentResolver().call(Uri.parse("content://probe.owner.identity"),"id",null,null));
  }else if(op.equals("network")){
   new Thread(()->network()).start();
   return;
  }else{
   DevicePolicyManager d=getSystemService(DevicePolicyManager.class);
   ComponentName c=new ComponentName(this,Admin.class);
   if(getPackageName().equals("probe.owner") && d.isDeviceOwnerApp(getPackageName())){
    log("policy result="+d.setApplicationHidden(c,"probe.peer",op.equals("hide"))+" hidden="+d.isApplicationHidden(c,"probe.peer"));
   }
  }
  // Keep the activity visible so am start -W can observe its first frame.
  log("done "+getPackageName()+" "+op);
 }
 void network(){
  try{
   log("localPermission="+checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK"));
   ServerSocket server=new ServerSocket(0);
   int port=server.getLocalPort();
   new Thread(()->{try{while(!server.isClosed())try(Socket s=server.accept()){s.getOutputStream().write(42);}}catch(Exception e){log("accept "+e.getClass());}}).start();
   connect("loopback",InetAddress.getLoopbackAddress(),port);
   try(ServerSocket closed=new ServerSocket(0)){int unused=closed.getLocalPort();closed.close();connect("closed",InetAddress.getLoopbackAddress(),unused);}
   for(NetworkInterface net:java.util.Collections.list(NetworkInterface.getNetworkInterfaces()))
    for(InetAddress addr:java.util.Collections.list(net.getInetAddresses()))
     if(addr instanceof Inet4Address && !addr.isLoopbackAddress())connect(net.getName(),addr,port);
   NsdManager n=getSystemService(NsdManager.class);
   NsdServiceInfo info=new NsdServiceInfo();
   info.setServiceType("_labproof._tcp.");info.setServiceName("ci-proof");info.setPort(port);
   n.registerService(info,1,new NsdManager.RegistrationListener(){
    public void onServiceRegistered(NsdServiceInfo s){
     log("registered");
     n.discoverServices("_labproof._tcp.",1,new NsdManager.DiscoveryListener(){
      public void onDiscoveryStarted(String t){log("discovering");}
      public void onDiscoveryStopped(String t){}
      public void onStartDiscoveryFailed(String t,int e){log("discovery error "+e);}
      public void onStopDiscoveryFailed(String t,int e){}
      public void onServiceLost(NsdServiceInfo x){}
      public void onServiceFound(NsdServiceInfo x){
       if(!x.getServiceName().equals(s.getServiceName()))return;
       log("found");
       n.resolveService(x,new NsdManager.ResolveListener(){
        public void onResolveFailed(NsdServiceInfo r,int e){log("resolve error "+e);}
        public void onServiceResolved(NsdServiceInfo r){log("resolved match="+(r.getPort()==port));}
       });
      }
     });
    }
    public void onRegistrationFailed(NsdServiceInfo s,int e){log("registration error "+e);}
    public void onServiceUnregistered(NsdServiceInfo s){}
    public void onUnregistrationFailed(NsdServiceInfo s,int e){}
   });
  }catch(Exception e){log("network error "+e.getClass());}
 }
 void connect(String name,InetAddress addr,int port){
  try(Socket s=new Socket()){
   s.connect(new InetSocketAddress(addr,port),2000);s.setSoTimeout(2000);
   log(name+" echo="+s.getInputStream().read());
  }catch(Exception e){log(name+" failure "+e.getClass());}
 }
}
