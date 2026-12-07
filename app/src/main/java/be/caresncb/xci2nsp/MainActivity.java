package be.caresncb.xci2nsp;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;

public class MainActivity extends Activity {
    private static final int REQ_KEYS = 1, REQ_XCI = 2, REQ_OUT = 3;

    private Uri xciUri;
    private String xciName;
    private TextView keysStatus, xciStatus, log;
    private Button convertBtn;
    private ProgressBar progress;
    private boolean busy;

    private File keysFile() { return new File(getFilesDir(), "prod.keys"); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("XCI → NSP");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Pour tes propres dumps. Les clés viennent de ta console (Lockpick_RCM).");
        sub.setPadding(0, 0, 0, pad);
        root.addView(sub);

        Button keysBtn = new Button(this);
        keysBtn.setText("1. Choisir prod.keys");
        keysBtn.setOnClickListener(v -> pick(REQ_KEYS));
        root.addView(keysBtn);
        keysStatus = new TextView(this);
        root.addView(keysStatus);

        Button xciBtn = new Button(this);
        xciBtn.setText("2. Choisir le fichier XCI");
        xciBtn.setOnClickListener(v -> pick(REQ_XCI));
        root.addView(xciBtn);
        xciStatus = new TextView(this);
        xciStatus.setText("Aucun XCI sélectionné");
        root.addView(xciStatus);

        convertBtn = new Button(this);
        convertBtn.setText("3. Convertir en NSP");
        convertBtn.setOnClickListener(v -> chooseOutput());
        root.addView(convertBtn);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        root.addView(progress);

        ScrollView sv = new ScrollView(this);
        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(12);
        log.setGravity(Gravity.TOP);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        refreshKeys();
        refreshButton();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void pick(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, req);
    }

    private void chooseOutput() {
        if (xciUri == null || busy) return;
        String base = xciName != null ? xciName.replaceAll("(?i)\\.xci$", "") : "jeu";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, base + ".nsp");
        startActivityForResult(i, REQ_OUT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_KEYS) importKeys(uri);
        else if (req == REQ_XCI) {
            xciUri = uri;
            xciName = displayName(uri);
            xciStatus.setText("XCI : " + xciName);
            refreshButton();
        } else if (req == REQ_OUT) startConversion(uri);
    }

    private void importKeys(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(keysFile())) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            append("Erreur lecture prod.keys : " + e.getMessage());
        }
        refreshKeys();
    }

    private byte[] loadHeaderKey() {
        if (!keysFile().exists()) return null;
        try (FileReader r = new FileReader(keysFile())) {
            return XciConverter.readHeaderKey(r);
        } catch (Exception e) {
            return null;
        }
    }

    private void refreshKeys() {
        byte[] k = loadHeaderKey();
        if (k != null) {
            keysStatus.setText("✔ prod.keys chargé (header_key trouvée)");
            keysStatus.setTextColor(Color.rgb(40, 160, 70));
        } else {
            keysStatus.setText("✖ Pas de prod.keys : conversion brute sans patch des NCA (déconseillé)");
            keysStatus.setTextColor(Color.rgb(200, 120, 0));
        }
    }

    private void refreshButton() { convertBtn.setEnabled(xciUri != null && !busy); }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        return uri.getLastPathSegment();
    }

    private void append(String s) { runOnUiThread(() -> log.append(s + "\n")); }

    private void startConversion(Uri outUri) {
        busy = true;
        refreshButton();
        log.setText("");
        progress.setProgress(0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final byte[] key = loadHeaderKey();
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try (ParcelFileDescriptor inPfd = getContentResolver().openFileDescriptor(xciUri, "r");
                 ParcelFileDescriptor outPfd = getContentResolver().openFileDescriptor(outUri, "rwt");
                 FileChannel in = new FileInputStream(inPfd.getFileDescriptor()).getChannel();
                 FileChannel out = new FileOutputStream(outPfd.getFileDescriptor()).getChannel()) {
                XciConverter.convert(in, out, key, new XciConverter.Listener() {
                    @Override public void onProgress(long done, long total) {
                        int p = total > 0 ? (int) (done * 1000 / total) : 0;
                        runOnUiThread(() -> progress.setProgress(p));
                    }
                    @Override public void onLog(String msg) { append(msg); }
                });
                append("Durée : " + (System.currentTimeMillis() - t0) / 1000 + " s");
            } catch (Throwable e) {
                append("ERREUR : " + e.getMessage());
            } finally {
                runOnUiThread(() -> {
                    busy = false;
                    refreshButton();
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                });
            }
        }).start();
    }
}
