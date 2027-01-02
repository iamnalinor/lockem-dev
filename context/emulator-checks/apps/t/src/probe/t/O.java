package probe.t;
import android.content.*; import android.app.admin.DevicePolicyManager; import android.util.Log;
public class O extends android.app.Activity { protected void onCreate(android.os.Bundle b){super.onCreate(b);
 try{ DevicePolicyManager d=getSystemService(DevicePolicyManager.class); ComponentName c=new ComponentName(this,D.class);
 String n=getIntent().getStringExtra("name"); d.setOrganizationName(c,n);
 Log.i("PORG","set name="+n+" now="+d.getOrganizationName(c)+" owner="+d.isDeviceOwnerApp(getPackageName()));}catch(Exception e){Log.i("PORG","err "+e);} finish();} }
