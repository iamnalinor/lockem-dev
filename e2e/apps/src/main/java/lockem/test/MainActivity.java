package lockem.test;

import android.app.Activity;
import android.os.Bundle;

/** Two screens to walk through: one button is found by its text, the other by its description. */
public final class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        showFirst();
    }

    private void showFirst() {
        setContentView(R.layout.first);
        findViewById(R.id.next).setOnClickListener(view -> showSecond());
    }

    private void showSecond() {
        setContentView(R.layout.second);
        findViewById(R.id.back).setOnClickListener(view -> showFirst());
    }
}
