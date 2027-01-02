package lab;
import android.content.Context;
import android.net.nsd.*;
import android.os.Build;
import android.provider.Settings;
import io.github.muntashirakon.adb.*;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.security.cert.Certificate;
import java.security.spec.*;
import java.util.*;
import java.util.concurrent.*;
import org.bouncycastle.asn1.*;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.*;
/** Wireless debugging client inside the ordinary app process. */
public class Adb extends AbsAdbConnectionManager {
 static Adb one;
 static Context ctx;
 static final int PORT=47001;
 PrivateKey key;Certificate cert;
 protected PrivateKey getPrivateKey(){return key;}
 protected Certificate getCertificate(){return cert;}
 protected String getDeviceName(){return "lab";}
 static void log(String s){L.log("adb: "+s);}
 static Adb get()throws Exception{
  if(one!=null)return one;
  Adb a=new Adb();
  a.setApi(Build.VERSION.SDK_INT);a.setTimeout(10,TimeUnit.SECONDS);a.setThrowOnUnauthorised(true);
  Path k=ctx.getFilesDir().toPath().resolve("k"),c=ctx.getFilesDir().toPath().resolve("c");
  if(!Files.exists(c)){
   KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);
   java.security.KeyPair p=g.generateKeyPair();
   AlgorithmIdentifier alg=new AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption,DERNull.INSTANCE);
   V3TBSCertificateGenerator t=new V3TBSCertificateGenerator();
   t.setSerialNumber(new ASN1Integer(BigInteger.ONE));t.setSignature(alg);
   t.setIssuer(new X500Name("CN=lab"));t.setSubject(new X500Name("CN=lab"));
   t.setStartDate(new Time(new Date(System.currentTimeMillis()-86400000L)));t.setEndDate(new Time(new Date(System.currentTimeMillis()+864000000L)));
   t.setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(p.getPublic().getEncoded()));
   TBSCertificate tbs=t.generateTBSCertificate();
   Signature s=Signature.getInstance("SHA256withRSA");s.initSign(p.getPrivate());s.update(tbs.getEncoded("DER"));
   Files.write(k,p.getPrivate().getEncoded());
   Files.write(c,new DERSequence(new ASN1Encodable[]{tbs,alg,new DERBitString(s.sign())}).getEncoded("DER"));
  }
  a.key=KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(k)));
  a.cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Files.readAllBytes(c)));
  return one=a;
 }
 /** mDNS keeps the service of a closed port next to the new one, so only a port that accepts a connection counts. */
 static void resolve(NsdManager n,NsdServiceInfo s,CompletableFuture<InetSocketAddress> f){
  n.resolveService(s,new NsdManager.ResolveListener(){
   public void onResolveFailed(NsdServiceInfo r,int e){ // 3: another resolve is running, older versions allow one at a time
    if(e!=NsdManager.FAILURE_ALREADY_ACTIVE){log("resolve error "+e);return;}
    new Thread(()->{try{Thread.sleep(200);}catch(InterruptedException x){return;}if(!f.isDone())resolve(n,s,f);}).start();}
   public void onServiceResolved(NsdServiceInfo r){new Thread(()->{
    InetSocketAddress a=new InetSocketAddress(r.getHost(),r.getPort());
    try(Socket k=new Socket()){k.connect(a,1000);f.complete(a);}catch(IOException x){log("stale port "+a);}}).start();}});
 }
 /** Own discovery, so a miss is visible as "no service" and not as a library timeout. */
 static InetSocketAddress find(String type)throws Exception{
  NsdManager n=ctx.getSystemService(NsdManager.class);
  CompletableFuture<InetSocketAddress> f=new CompletableFuture<>();
  NsdManager.DiscoveryListener l=new NsdManager.DiscoveryListener(){
   public void onDiscoveryStarted(String t){}
   public void onDiscoveryStopped(String t){}
   public void onStartDiscoveryFailed(String t,int e){f.completeExceptionally(new IOException("discovery error "+e));}
   public void onStopDiscoveryFailed(String t,int e){}
   public void onServiceLost(NsdServiceInfo s){}
   public void onServiceFound(NsdServiceInfo s){
    log("found "+s.getServiceName().replaceAll("adb-.*-","adb-*-"));
    resolve(n,s,f);}
  };
  long t=System.nanoTime();
  n.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,l);
  try{InetSocketAddress a=f.get(15,TimeUnit.SECONDS);log("mdns "+type+" "+a+" in "+(System.nanoTime()-t)/1000000+" ms");return a;}
  finally{n.stopServiceDiscovery(l);}
 }
 /** Stops at an end marker: libadb 3.1.1 waits forever when the peer closes before the first read. */
 static String sh(String cmd)throws Exception{
  try(AdbStream s=get().openStream("shell:"+cmd+"; echo lab-end")){
   StringBuilder o=new StringBuilder();
   InputStream i=s.openInputStream();byte[] b=new byte[4096];
   while(o.indexOf("lab-end")<0){int n=i.read(b);if(n<=0)break;o.append(new String(b,0,n,"UTF-8"));}
   int e=o.indexOf("lab-end");
   return (e<0?o+" (no end marker)":o.substring(0,e)).trim();
  }
 }
 static boolean connect(){
  try{
   if(get().isConnected())return true;
   InetSocketAddress a=find("_adb-tls-connect._tcp");
   boolean ok=get().connect(a.getAddress().getHostAddress(),a.getPort());
   log("connect="+ok+" connected="+get().isConnected());
   return get().isConnected();
  }catch(Exception e){log("connect failed "+e+" at "+(e.getStackTrace().length>0?e.getStackTrace()[0]:"?")+" cause="+e.getCause());return false;}
 }
 static String ping(){
  try(Socket s=new Socket()){
   s.connect(new InetSocketAddress("127.0.0.1",PORT),1000);s.setSoTimeout(1000);
   String r=new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
   return r==null?"dead (empty)":"alive "+r;
  }catch(Exception e){return "dead";}
 }
 static int global(String k){return Settings.Global.getInt(ctx.getContentResolver(),k,-1);}
 static String state(){return "adb_enabled="+global("adb_enabled")+" adb_wifi_enabled="+global("adb_wifi_enabled")+" developer="+global("development_settings_enabled")+" daemon="+ping();}
 static void put(String k,int v){boolean ok=Settings.Global.putInt(ctx.getContentResolver(),k,v);log("put "+k+"="+v+" accepted="+ok);}
 static void daemon(){
  String p=ping();
  if(p.startsWith("alive"))return;
  if(!connect())return;
  try{log("start daemon: "+sh(ctx.getApplicationInfo().nativeLibraryDir+"/liblabd.so beat "+PORT+" ready"));}catch(Exception e){log("start failed "+e);}
 }
 static void bye(){try{get().disconnect();log("disconnected");}catch(Exception e){log("disconnect "+e);}}
 /** Samples the daemon and the switches for a fixed window and logs every change. */
 static void watch(String tag,int seconds)throws Exception{
  long t=System.nanoTime();String last="";
  while(System.nanoTime()-t<seconds*1000000000L){
   String s=state().replaceAll(" up=.*","");
   if(!s.equals(last)){log(tag+" +"+(System.nanoTime()-t)/1000000+"ms "+s);last=s;}
   Thread.sleep(200);
  }
  log(tag+" END "+state());
 }
 public static void run(Context c,String[] a)throws Exception{
  ctx=c.getApplicationContext();
  switch(a[1]){
   case "pair":{
    InetSocketAddress t=find("_adb-tls-pairing._tcp");
    try{log("pair="+get().pair(t.getAddress().getHostAddress(),t.getPort(),a[2]));}
    catch(Exception e){log("pair failed "+e+" cause="+e.getCause());}
    break;}
   case "connect":log("connect result="+connect());if(get().isConnected())log("shell says: "+sh("id; cat /proc/self/attr/current"));break;
   case "again":{ // how long a stale mDNS port survives the return of the network
    long t=System.nanoTime();
    while(System.nanoTime()-t<160_000_000_000L){
     boolean ok=connect();log("again +"+(System.nanoTime()-t)/1000000000+"s connected="+ok);
     if(ok)break;
     Thread.sleep(8000);
    }
    break;}
   case "newkey":{
    bye();for(String f:new String[]{"k","c"})Files.deleteIfExists(ctx.getFilesDir().toPath().resolve(f));
    one=null;get();log("new key made");break;}
   case "open":daemon();watch("open",3);break;
   case "close":bye();watch("after disconnect",8);break;
   case "burst":{
    if(!connect())break;
    long t=System.nanoTime();
    String r=sh(ctx.getApplicationInfo().nativeLibraryDir+"/liblabd.so beat "+PORT+" ready");
    bye();
    log("burst "+r+" start+disconnect ms="+(System.nanoTime()-t)/1000000);
    watch("burst",10);break;}
   case "race":{
    if(!connect())break;
    String lib=ctx.getApplicationInfo().nativeLibraryDir+"/liblabd.so";
    log("terminal: "+sh("tty; ps -o PID,PPID,PGID,TTY,ARGS -p $$"));
    for(String m:new String[]{"","late","ready"}){
     int alive=0;
     for(int i=0;i<10;i++){
      int port=47100+i+(m.equals("late")?10:m.equals("ready")?20:0);
      String r=sh(lib+" beat "+port+" "+m);
      Thread.sleep(600);
      try(Socket s=new Socket()){s.connect(new InetSocketAddress("127.0.0.1",port),1000);if(s.getInputStream().read()>0)alive++;}catch(IOException e){}
      if(i==0)log("race first: "+r);
     }
     log("race mode="+(m.isEmpty()?"plain":m)+" alive="+alive+"/10");
    }
    bye();break;}
   case "state":watch("state",Integer.parseInt(a[2]));break;
   case "usb0":
    daemon();bye();
    put("adb_enabled",0);watch("usb0 wifi1",8);
    log("wireless still serves="+connect());bye();
    put("adb_enabled",1);watch("usb back",6);break;
   case "wifi0":
    daemon();bye();
    put("adb_wifi_enabled",0);watch("usb1 wifi0",8);
    put("adb_wifi_enabled",1);watch("wifi back",8);break;
   case "dev0":
    daemon();bye();
    put("development_settings_enabled",0);watch("dev0",6);
    put("development_settings_enabled",1);break;
   case "both0":
    daemon();bye();
    put("adb_enabled",0);put("adb_wifi_enabled",0);watch("both0",8);
    put("adb_enabled",1);watch("both0 then usb1",5);break;
   case "loss":
    daemon();bye();
    put("adb_enabled",0);watch("usb0 then network lost",25);
    put("adb_enabled",1);watch("usb back",5);break;
  }
 }
}
