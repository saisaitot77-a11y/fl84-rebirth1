package com.fl84.rebirth;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import java.io.*;
import java.util.zip.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String RESULT = "com.fl84.rebirth.INSTALL";
    private static final int PICK = 1;
    private SharedPreferences prefs;
    private Hud hud;
    private String status = "Press PLAY to start";
    private String pending = "";
    private volatile boolean busy;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                startActivity(confirm);
                return;
            }
            busy = false;
            if (code == PackageInstaller.STATUS_SUCCESS) {
                String name = i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
                if (name == null) name = pending;
                prefs.edit().putString("package", name).apply();
                say("Installed. Press PLAY");
            } else {
                say("Install failed: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        hud = new Hud(this);
        setContentView(hud);
        IntentFilter filter = new IntentFilter(RESULT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, filter);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(receiver);
        super.onDestroy();
    }

    private void say(final String text) {
        runOnUiThread(() -> { status = text; hud.invalidate(); });
    }

    private boolean open(String name) {
        Intent game = name.isEmpty() ? null : getPackageManager().getLaunchIntentForPackage(name);
        if (game == null) return false;
        say("Starting the game");
        startActivity(game);
        return true;
    }

    private void play() {
        if (!busy && !open(prefs.getString("package", ""))) choose();
    }

    private void choose() {
        if (busy) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            say("Allow installs for this launcher, then press PLAY again");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        say("Pick your FL84 Rebirth .apkm file");
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null) return;
        Uri file = data.getData();
        busy = true;
        say("Reading the game file");
        new Thread(() -> install(file)).start();
    }

    // An .apkm is a zip with info.json and several .apk files. A plain .apk has AndroidManifest.xml.
    private void install(Uri file) {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.Session session = null;
        try {
            boolean plain = false;
            String name = "";
            try (ZipInputStream zip = new ZipInputStream(getContentResolver().openInputStream(file))) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    if (e.getName().equals("AndroidManifest.xml")) { plain = true; break; }
                    if (e.getName().equals("info.json")) {
                        ByteArrayOutputStream text = new ByteArrayOutputStream();
                        copy(zip, text);
                        name = new JSONObject(text.toString("UTF-8").replace("\uFEFF", "")).optString("pname");
                        break;
                    }
                }
            }
            if (open(name)) {
                prefs.edit().putString("package", name).apply();
                busy = false;
                return;
            }
            pending = name;
            int id = installer.createSession(new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL));
            session = installer.openSession(id);
            say("Preparing the game. This can take a few minutes");
            int count = 0;
            if (plain) {
                try (InputStream in = getContentResolver().openInputStream(file)) {
                    add(session, "base.apk", in);
                    count++;
                }
            } else {
                try (ZipInputStream zip = new ZipInputStream(getContentResolver().openInputStream(file))) {
                    for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                        if (e.getName().endsWith(".apk") && !e.getName().contains("/")) {
                            add(session, e.getName(), zip);
                            count++;
                        }
                    }
                }
            }
            if (count == 0) throw new IOException("no .apk inside this file");
            Intent reply = new Intent(RESULT).setPackage(getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            say("Confirm the install");
            session.commit(PendingIntent.getBroadcast(this, id, reply, flags).getIntentSender());
            session.close();
        } catch (Exception error) {
            if (session != null) session.abandon();
            busy = false;
            say("Could not install: " + error.getMessage());
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }

    private static void add(PackageInstaller.Session session, String name, InputStream in) throws IOException {
        try (OutputStream out = session.openWrite(name, 0, -1)) {
            copy(in, out);
            session.fsync(out);
        }
    }

    // Drawn on a 960 x 540 stage, scaled to fit any screen
    private class Hud extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float scale, left, top, angle;
        private final Bitmap art = BitmapFactory.decodeResource(getResources(), R.drawable.background);
        private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF box = new RectF();

        Hud(Context c) { super(c); }

        private void line(Canvas c, int color, float width, float x1, float y1, float x2, float y2) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(color);
            paint.setStrokeWidth(width);
            c.drawLine(x1, y1, x2, y2, paint);
        }

        private void text(Canvas c, String s, float x, float y, float size, int color, boolean center) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            paint.setTextAlign(center ? Paint.Align.CENTER : Paint.Align.LEFT);
            c.drawText(s, x, y, paint);
        }

        private void ring(Canvas c, float radius, int color, float width, int parts, float sweep, float start) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(color);
            paint.setStrokeWidth(width);
            for (int i = 0; i < parts; i++)
                c.drawArc(830 - radius, 440 - radius, 830 + radius, 440 + radius,
                        start + i * 360f / parts, sweep, false, paint);
        }

        @Override protected void onDraw(Canvas c) {
            c.drawColor(0xff0b0a24);
            float fill = Math.max((float) getWidth() / art.getWidth(), (float) getHeight() / art.getHeight());
            float w = art.getWidth() * fill, h = art.getHeight() * fill;
            box.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
            c.drawBitmap(art, null, box, smooth);
            scale = Math.min(getWidth() / 960f, getHeight() / 540f);
            left = (getWidth() - 960 * scale) / 2;
            top = (getHeight() - 540 * scale) / 2;
            c.translate(left, top);
            c.scale(scale, scale);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xcc0b0a24);
            c.drawRoundRect(24, 438, 660, 520, 14, 14, paint);
            c.drawCircle(830, 440, 88, paint);

            ring(c, 86, 0xff1b1950, 2, 1, 360, 0);
            ring(c, 76, 0xff35e7ff, 7, 3, 70, angle);
            ring(c, 65, 0xffff3d8a, 3, 4, 40, -angle * 1.5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff15133a);
            c.drawCircle(830, 440, 55, paint);
            text(c, busy ? "LOADING" : "PLAY", 830, busy ? 447 : 452, busy ? 20 : 34, 0xffeaf6ff, true);

            text(c, status.length() > 62 ? status.substring(0, 62) + "..." : status, 44, 470, 19, 0xffeaf6ff, false);
            text(c, "CHOOSE GAME FILE", 44, 504, 18, 0xff35e7ff, false);
            text(c, "LOG OUT", 340, 504, 18, 0xffff3d8a, false);
            String diamonds = getIntent().getStringExtra("diamonds");
            if (diamonds != null && !diamonds.isEmpty()) text(c, diamonds + " diamonds", 780, 44, 24, 0xff0b0a24, false);
            angle = (angle + (busy ? 5 : .6f)) % 360;
            postInvalidateDelayed(30);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            float x = (e.getX() - left) / scale, y = (e.getY() - top) / scale;
            if (Math.hypot(x - 830, y - 440) < 90) play();
            else if (x < 320 && y > 480) choose();
            else if (x < 460 && y > 480 && !busy) {
                getSharedPreferences("account", MODE_PRIVATE).edit().clear().apply();
                startActivity(new Intent(MainActivity.this, LoginActivity.class));
                finish();
            }
            return true;
        }
    }
}
