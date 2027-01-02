package lockem.test;

import android.accounts.AbstractAccountAuthenticator;
import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.accounts.AccountManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/** Android keeps accounts only for an app that has such a service. One account refuses removal. */
public final class AccountService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return new Authenticator(this).getIBinder();
    }

    private static final class Authenticator extends AbstractAccountAuthenticator {
        Authenticator(Context context) {
            super(context);
        }

        @Override
        public Bundle getAccountRemovalAllowed(AccountAuthenticatorResponse response, Account account) {
            Bundle result = new Bundle();
            result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, !"refuse".equals(account.name));
            return result;
        }

        @Override
        public Bundle editProperties(AccountAuthenticatorResponse response, String type) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle addAccount(
                AccountAuthenticatorResponse response,
                String type,
                String tokenType,
                String[] features,
                Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle confirmCredentials(AccountAuthenticatorResponse response, Account account, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle getAuthToken(
                AccountAuthenticatorResponse response, Account account, String tokenType, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getAuthTokenLabel(String tokenType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle updateCredentials(
                AccountAuthenticatorResponse response, Account account, String tokenType, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle hasFeatures(AccountAuthenticatorResponse response, Account account, String[] features) {
            throw new UnsupportedOperationException();
        }
    }
}
