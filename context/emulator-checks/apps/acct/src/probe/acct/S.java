package probe.acct;
import android.accounts.*; import android.content.*; import android.os.*;
public class S extends android.app.Service { public IBinder onBind(Intent i){return new AbstractAccountAuthenticator(this){
 public Bundle getAccountRemovalAllowed(AccountAuthenticatorResponse r,Account a){boolean ref=getSharedPreferences("p",0).getBoolean("refuse",false);android.util.Log.i("PACCT","getAccountRemovalAllowed refuse="+ref);Bundle x=new Bundle();x.putBoolean(AccountManager.KEY_BOOLEAN_RESULT,!ref);return x;}
 public Bundle editProperties(AccountAuthenticatorResponse r,String t){return null;} public Bundle addAccount(AccountAuthenticatorResponse r,String t,String a,String[] f,Bundle o){return null;}
 public Bundle confirmCredentials(AccountAuthenticatorResponse r,Account a,Bundle o){return null;} public Bundle getAuthToken(AccountAuthenticatorResponse r,Account a,String t,Bundle o){return null;}
 public String getAuthTokenLabel(String t){return t;} public Bundle updateCredentials(AccountAuthenticatorResponse r,Account a,String t,Bundle o){return null;} public Bundle hasFeatures(AccountAuthenticatorResponse r,Account a,String[] f){return null;}}.getIBinder();} }
