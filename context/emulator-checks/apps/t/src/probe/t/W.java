package probe.t;
import android.util.Log; import java.io.*;
public class W extends android.app.Activity { protected void onCreate(android.os.Bundle b){super.onCreate(b);
 String body="#!/system/bin/sh\necho script-ran uid=$(id -u) from=$0\nsetsid sh -c 'sleep 600; :' </dev/null >/dev/null 2>&1 &\necho child=$!\n";
 File files=getExternalFilesDir(null);
 for(File d:new File[]{files, files.getParentFile()}){ File f=new File(d,"run.sh");
  try(FileOutputStream o=new FileOutputStream(f)){o.write(body.getBytes());Log.i("PW","wrote "+f+" len="+f.length());}catch(Exception e){Log.i("PW","FAIL "+f+" "+e);} }
 finish();} }
