import android.accounts.*; import android.os.*; import java.lang.reflect.*; import java.util.concurrent.*;
public class Rm {
 public static void main(String[] args) throws Exception {
  System.out.println("uid="+android.os.Process.myUid());
  IBinder b=(IBinder)Class.forName("android.os.ServiceManager").getMethod("getService",String.class).invoke(null,"account");
  Object am=Class.forName("android.accounts.IAccountManager$Stub").getMethod("asInterface",IBinder.class).invoke(null,b);
  final CountDownLatch l=new CountDownLatch(1);
  IAccountManagerResponse r=new IAccountManagerResponse.Stub(){
   public void onResult(Bundle v){System.out.println("onResult booleanResult="+(v==null?null:v.get(AccountManager.KEY_BOOLEAN_RESULT))+" hasIntent="+(v!=null&&v.containsKey(AccountManager.KEY_INTENT)));l.countDown();}
   public void onError(int c,String m){System.out.println("onError "+c+" "+m);l.countDown();}
  };
  Account a=new Account(args.length>0?args[0]:"test",args.length>1?args[1]:"probe.acct.type");
  for(Method m:am.getClass().getMethods()) if(m.getName().equals("removeAccountAsUser")){
   try{ System.out.println("calling "+m); m.invoke(am,r,a,false,0); if(!l.await(60,TimeUnit.SECONDS))System.out.println("no response in 60s"); }
   catch(InvocationTargetException e){System.out.println("THREW "+e.getCause());}
   System.exit(0); }
  System.out.println("removeAccountAsUser not found");
 }
}
