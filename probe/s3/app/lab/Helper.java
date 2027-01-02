package lab;
import android.content.AttributionSource;
import android.os.*;
import java.io.FileDescriptor;
import java.lang.reflect.*;
/** Runs through app_process as uid 2000, never inside the app. */
public class Helper {
 public static void main(String[] a)throws Exception{
  try{
   Object am=Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
   Object holder=null;
   for(Method m:am.getClass().getMethods())
    if(m.getName().equals("getContentProviderExternal"))holder=m.invoke(am,a[1],0,new Binder(),"lab");
   if(holder==null){System.out.println("helper: no provider");return;}
   Object p=holder.getClass().getField("provider").get(holder);
   android.content.pm.ProviderInfo i=(android.content.pm.ProviderInfo)holder.getClass().getField("info").get(holder);
   System.out.println("helper: authority belongs to "+i.packageName+" uid="+i.applicationInfo.uid);
   Bundle x=new Bundle();
   if(a[0].equals("fd"))x.putParcelable("fd",ParcelFileDescriptor.fromFd(Integer.parseInt(a[2])));
   if(a[0].equals("binder"))x.putBinder("b",new Binder(){
    protected boolean onTransact(int c,Parcel d,Parcel r,int f){
     if(c!=1)return false;
     System.out.println("daemon binder got "+d.readString()+" from uid="+Binder.getCallingUid()+" pid="+Binder.getCallingPid());
     r.writeString("pong from pid "+android.os.Process.myPid());return true;}});
   Bundle out=null;
   for(Method m:p.getClass().getMethods()){
    if(!m.getName().equals("call"))continue;
    Class<?>[] t=m.getParameterTypes();
    if(Build.VERSION.SDK_INT>=31&&t[0].getSimpleName().equals("AttributionSource"))
     out=(Bundle)m.invoke(p,new AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build(),a[1],a[0],null,x);
    else if(Build.VERSION.SDK_INT==30&&t.length==6)
     out=(Bundle)m.invoke(p,"com.android.shell",null,a[1],a[0],null,x);
   }
   System.out.println("helper "+a[0]+" pid="+android.os.Process.myPid()+" result="+out);
   if(a[0].equals("binder")){
    out.getBinder("app").linkToDeath(()->System.out.println("daemon noticed app death"),0);
    Thread.sleep(Long.parseLong(a[2])*1000);
   }
  }catch(InvocationTargetException e){System.out.println("helper threw "+e.getCause());}
  System.out.flush();
  System.exit(0);
 }
}
