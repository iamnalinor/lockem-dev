package probe.t;
import android.util.Log; import android.view.KeyEvent;
public class K extends android.accessibilityservice.AccessibilityService {
 protected void onServiceConnected(){Log.i("PKEY","connected flags="+getServiceInfo().flags+" caps="+getServiceInfo().getCapabilities());}
 protected boolean onKeyEvent(KeyEvent e){
  boolean on=getSystemService(android.os.PowerManager.class).isInteractive();
  boolean locked=getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
  Log.i("PKEY","key="+KeyEvent.keyCodeToString(e.getKeyCode())+" action="+e.getAction()+" rep="+e.getRepeatCount()+" interactive="+on+" locked="+locked+" dev="+e.getDeviceId()+" source="+e.getSource()+" flags="+e.getFlags());
  return false;}
 public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent e){}
 public void onInterrupt(){}
 public boolean onUnbind(android.content.Intent i){Log.i("PKEY","unbind");return false;}
}
