package android.accounts;
public interface IAccountManagerResponse extends android.os.IInterface {
 void onResult(android.os.Bundle value) throws android.os.RemoteException;
 void onError(int code, String message) throws android.os.RemoteException;
 abstract class Stub extends android.os.Binder implements IAccountManagerResponse { public android.os.IBinder asBinder(){return this;} }
}
