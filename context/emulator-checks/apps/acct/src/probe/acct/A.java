package probe.acct;
import android.accounts.*;
public class A extends android.app.Activity { protected void onCreate(android.os.Bundle b){super.onCreate(b);
 getSharedPreferences("p",0).edit().putBoolean("refuse",getIntent().getBooleanExtra("refuse",false)).commit();
 boolean ok=AccountManager.get(this).addAccountExplicitly(new Account("test","probe.acct.type"),"x",null);
 android.util.Log.i("PACCT","added="+ok+" refuse="+getIntent().getBooleanExtra("refuse",false));finish();} }
