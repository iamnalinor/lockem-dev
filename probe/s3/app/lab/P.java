package lab;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
/** Entry point the daemon calls. Logs who called and what it handed over. */
public class P extends ContentProvider {
 static IBinder daemon;
 static final Binder MINE=new Binder();
 public boolean onCreate(){return true;}
 public Bundle call(String m,String arg,Bundle x){
  int uid=Binder.getCallingUid(),pid=Binder.getCallingPid();
  L.log("provider "+m+" from uid="+uid+" pid="+pid+" package="+getCallingPackage()+" appPid="+android.os.Process.myPid());
  Bundle r=new Bundle();
  r.putInt("sawUid",uid);
  if(x==null)return r;
  if(m.equals("binder")){
   daemon=x.getBinder("b");
   r.putBinder("app",MINE);
   new Thread(()->{
    Parcel d=Parcel.obtain(),a=Parcel.obtain();
    try{
     daemon.linkToDeath(()->L.log("app noticed daemon binder death"),0);
     d.writeString("ping");
     boolean ok=daemon.transact(1,d,a,0);
     L.log("app to daemon binder ok="+ok+" reply="+a.readString());
    }catch(Exception e){L.log("app to daemon binder failed "+e);}
   }).start();
  }
  if(m.equals("fd")){
   x.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
   ParcelFileDescriptor p=x.getParcelable("fd");
   new Thread(()->{
    try(FileOutputStream o=new FileOutputStream(p.getFileDescriptor());FileInputStream i=new FileInputStream(p.getFileDescriptor())){
     o.write("app-over-handed-fd\n".getBytes());
     L.log("app reads handed fd: "+new BufferedReader(new InputStreamReader(i)).readLine());
     Thread.sleep(60000);
    }catch(Exception e){L.log("handed fd failed "+e);}
   }).start();
  }
  return r;
 }
 public android.database.Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
 public String getType(Uri u){return null;}
 public Uri insert(Uri u,ContentValues v){return null;}
 public int delete(Uri u,String s,String[] a){return 0;}
 public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}
