package lab;
import android.content.*;
import android.net.*;
import android.os.*;
import android.util.Log;
import android.view.KeyEvent;
import java.io.*;
import java.net.*;
/** One operation per launch; every result goes to logcat tag Lab. */
public class L extends android.app.Activity {
 static void log(String s){Log.i("Lab",s);}
 protected void onCreate(Bundle b){
  super.onCreate(b);
  setShowWhenLocked(true);
  setContentView(new android.widget.TextView(this));
  Intent i=getIntent();
  String op=i.getStringExtra("op"),nonce=i.getStringExtra("nonce"),pkg=getPackageName();
  new Thread(()->{
   try{
    String[] a=op.split(",");
    log(pkg+" uid="+android.os.Process.myUid()+" op="+op);
    if(a[0].equals("dial"))dial(a[1],a[2]);
    else if(a[0].equals("listen"))listen(a[1]);
    else if(a[0].equals("call"))call(a[1]);
    else if(a[0].equals("proc"))proc(a[1]);
    else if(a[0].equals("adb"))Class.forName("lab.Adb").getMethod("run",Context.class,String[].class).invoke(null,this,a);
   }catch(Throwable e){log("op failed "+(e.getCause()!=null?e.getCause():e));}
   log("done "+nonce);
  }).start();
 }
 public boolean dispatchKeyEvent(KeyEvent e){
  log("key "+e.getKeyCode()+" action="+e.getAction()+" repeat="+e.getRepeatCount()+" canceled="+e.isCanceled());
  return super.dispatchKeyEvent(e);
 }
 static String creds(LocalSocket s)throws IOException{Credentials c=s.getPeerCredentials();return "uid="+c.getUid()+" pid="+c.getPid();}
 void dial(String kind,String name){
  String who=getPackageName()+" dial "+kind+" "+name;
  try{
   if(kind.equals("tcp")){
    try(Socket s=new Socket()){
     s.connect(new InetSocketAddress("127.0.0.1",Integer.parseInt(name)),3000);s.setSoTimeout(3000);
     s.getOutputStream().write(("from-app "+getPackageName()+"\n").getBytes());
     log(who+" ok reply="+new BufferedReader(new InputStreamReader(s.getInputStream())).readLine());
    }
   }else{
    try(LocalSocket s=new LocalSocket()){
     s.connect(new LocalSocketAddress(name,kind.equals("abs")?LocalSocketAddress.Namespace.ABSTRACT:LocalSocketAddress.Namespace.FILESYSTEM));
     s.setSoTimeout(3000);
     log(who+" connected peer "+creds(s));
     s.getOutputStream().write(("from-app "+getPackageName()+"\n").getBytes());
     log(who+" ok reply="+new BufferedReader(new InputStreamReader(s.getInputStream())).readLine());
    }
   }
  }catch(Exception e){log(who+" failed "+e);}
 }
 void accept(String tag,LocalServerSocket ss){
  new Thread(()->{for(;;)try(LocalSocket s=ss.accept()){
    s.setSoTimeout(3000);
    String line=new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
    log("app accepted "+tag+" peer "+creds(s)+" line="+line);
    s.getOutputStream().write(("from-app-server "+getPackageName()+"\n").getBytes());
   }catch(Exception e){log("app accept "+tag+" "+e);}}).start();
 }
 void listen(String name)throws Exception{
  try{accept("abs",new LocalServerSocket(name));log("app listens abs "+name);}catch(Exception e){log("app listen abs failed "+e);}
  File f=new File(getFilesDir(),"s");f.delete();
  LocalSocket u=new LocalSocket();
  u.bind(new LocalSocketAddress(f.getPath(),LocalSocketAddress.Namespace.FILESYSTEM));
  android.system.Os.chmod(f.getPath(),0777);android.system.Os.chmod(getFilesDir().getPath(),0711);android.system.Os.chmod(getDataDir().getPath(),0711);
  accept("fs",new LocalServerSocket(u.getFileDescriptor()));
  log("app listens fs "+f.getPath());
  keep=u;
  ServerSocket t=new ServerSocket(47010,5,InetAddress.getByName("127.0.0.1"));
  new Thread(()->{for(;;)try(Socket s=t.accept()){log("app accepted tcp");s.getOutputStream().write("from-app-server tcp\n".getBytes());}catch(Exception e){log("tcp "+e);}}).start();
  log("app listens tcp 47010");
 }
 static LocalSocket keep;
 void call(String auth){
  try{log(getPackageName()+" call "+auth+" -> "+getContentResolver().call(Uri.parse("content://"+auth),"hello",null,null));}
  catch(Exception e){log(getPackageName()+" call "+auth+" failed "+e);}
 }
 void proc(String pid){
  try(FileInputStream f=new FileInputStream("/proc/"+pid+"/cmdline")){byte[] b=new byte[200];int n=f.read(b);log("app reads cmdline "+n);}
  catch(Exception e){log("app reads cmdline failed "+e);}
 }
}
