package dev.trufflestar.probe;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public final class ProbeActivity extends Activity {
  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    TextView view = new TextView(this);
    view.setText(2 + 3 == 5 ? "android:5" : "unexpected result");
    setContentView(view);
  }
}
