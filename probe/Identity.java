package lab;
import android.content.*;
import android.net.Uri;
import android.os.*;
public class Identity extends ContentProvider {
 public boolean onCreate(){return true;}
 public Bundle call(String m,String arg,Bundle extras){
   int uid=Binder.getCallingUid();
   Bundle result=new Bundle();
   result.putInt("caller",uid);
   result.putInt("signature",getContext().getPackageManager().checkSignatures(uid,android.os.Process.myUid()));
   result.putBoolean("sameUid",uid==android.os.Process.myUid());
   android.util.Log.i("Proof","identity "+result);
   return result;
 }
 public android.database.Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
 public String getType(Uri u){return null;}
 public Uri insert(Uri u,ContentValues v){return null;}
 public int delete(Uri u,String s,String[] a){return 0;}
 public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}
