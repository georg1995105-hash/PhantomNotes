package pro.veor.notes.cmslockedfixtureqa;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Not launchable from other apps. Displays only test status, never opens real data. */
public final class FixtureActivity extends Activity {
    private TextView status;
    private Button get;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        l.addView(status);
        get = new Button(this);
        get.setText("Open synthetic protected copy");
        get.setAllCaps(false);
        l.addView(get);
        setContentView(l);
    }

    void ready(Runnable request) {
        status.setText("LOCKED — encrypted copy is present");
        get.setOnClickListener(v -> request.run());
        get.requestFocus();
    }
    void opened() {
        status.setText("OPENED — exact synthetic bytes match");
        get.setEnabled(false);
    }
}
