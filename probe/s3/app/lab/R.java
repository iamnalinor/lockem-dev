package lab;
import android.content.*;
/** Lets the rig deliver a pairing code while the Settings dialog stays open. */
public class R extends BroadcastReceiver {
 public void onReceive(Context c,Intent i){
  PendingResult p=goAsync();
  String op=i.getStringExtra("op"),nonce=i.getStringExtra("nonce");
  new Thread(()->{
   try{Class.forName("lab.Adb").getMethod("run",Context.class,String[].class).invoke(null,c.getApplicationContext(),op.split(","));}
   catch(Throwable e){L.log("op failed "+(e.getCause()!=null?e.getCause():e));}
   L.log("done "+nonce);
   p.finish();
  }).start();
 }
}
