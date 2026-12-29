package com.fl84.rebirth;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.Toast;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONTokener;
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
    private static final String DISCORD = "https://discord.gg/6JX4jhkuQq";
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler timer = new Handler(Looper.getMainLooper());
    private volatile String access = "", diamonds = "0", online = "", myName = "";
    private volatile boolean connected;
    private volatile List<String[]> friends = new ArrayList<>();
    private final Runnable beat = new Runnable() {
        @Override public void run() { net.execute(() -> sync()); timer.postDelayed(this, 30000); }
    };
    private String status = "Choose your game to begin";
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
        access = String.valueOf(getIntent().getStringExtra("access"));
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

    @Override protected void onResume() { super.onResume(); timer.post(beat); }
    @Override protected void onPause() { timer.removeCallbacks(beat); super.onPause(); }

    // Calls a database function, renewing the sign-in once if it has expired. Network thread only.
    private String rpc(String fn, String name) {
        try {
            JSONObject body = new JSONObject();
            if (name != null) body.put("p_name", name);
            LoginActivity.Answer a = LoginActivity.post("/rest/v1/rpc/" + fn, body, access);
            if (a.code == 401) {
                SharedPreferences account = getSharedPreferences("account", MODE_PRIVATE);
                LoginActivity.Answer fresh = LoginActivity.post("/auth/v1/token?grant_type=refresh_token",
                        new JSONObject().put("refresh_token", account.getString("refresh", "")), "");
                if (fresh.code != 200) return null;
                JSONObject token = new JSONObject(fresh.body);
                access = token.getString("access_token");
                account.edit().putString("refresh", token.getString("refresh_token")).apply();
                a = LoginActivity.post("/rest/v1/rpc/" + fn, body, access);
            }
            if (a.code == 204) return "";
            return a.code == 200 ? String.valueOf(new JSONTokener(a.body).nextValue()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void sync() {
        String data = rpc("sync2", null);
        connected = data != null;
        if (data != null) {
            List<String[]> list = new ArrayList<>();
            for (String part : data.split("~")) {
                String[] f = part.split(":");   // kind, name, picture version
                if (f.length < 3) continue;
                if (f[0].equals("me")) myName = f[1]; else list.add(f);
            }
            friends = list;
            String count = rpc("online_count", null), balance = rpc("balance", null);
            if (count != null) online = count;
            if (balance != null) diamonds = balance;
        }
        hud.postInvalidate();
    }

    private void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show());
    }

    private void friend(String fn, String name) {
        net.execute(() -> {
            String result = rpc(fn, name);
            if (result == null) toast("That did not work. Try again");
            else if (!result.isEmpty() && !result.equals("ok")) toast(result);
            sync();
        });
    }

    private void ask(String title, java.util.function.Consumer<String> done) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    String value = input.getText().toString().trim();
                    if (!value.isEmpty()) done.accept(value);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void info(String title, String text) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("Close", null).show();
    }

    private void discord() {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DISCORD))); }
        catch (ActivityNotFoundException e) { info("Discord", DISCORD); }
    }

    private void settings() {
        new AlertDialog.Builder(this).setTitle("Settings")
                .setItems(new String[]{"Choose game file", "Forget installed game"}, (d, which) -> {
                    if (which == 0) choose();
                    else { prefs.edit().remove("package").apply(); say("Choose your game to begin"); }
                }).show();
    }

    private void logOut() {
        if (busy) return;
        net.execute(() -> {
            rpc("go_offline", null);
            getSharedPreferences("account", MODE_PRIVATE).edit().clear().apply();
            runOnUiThread(() -> { startActivity(new Intent(this, LoginActivity.class)); finish(); });
        });
    }

    // Same layout as the PC launcher, on its 1110 x 649 stage
    private class Hud extends View {
        private static final int RED = 0xffff2a4d, WHITE = 0xfff4f6fb, MUTED = 0xff8b95aa, PANEL = 0xe60c0e1c, GREEN = 0xff3ddc84;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Bitmap art = BitmapFactory.decodeResource(getResources(), R.drawable.background);
        private final Bitmap logo = BitmapFactory.decodeResource(getResources(), R.drawable.logo);
        private final Typeface font = Typeface.createFromAsset(getAssets(), "font.ttf");
        private float scale, left, top;
        private Canvas c;

        Hud(Context context) { super(context); }

        private void text(String s, float x, float y, float size, int color, boolean center, boolean title) {
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTypeface(title ? font : Typeface.DEFAULT);
            paint.setTextAlign(center ? Paint.Align.CENTER : Paint.Align.LEFT);
            c.drawText(s, x, y, paint);
        }

        private void rect(float x, float y, float r, float b, int color) {
            paint.setColor(color);
            c.drawRect(x, y, r, b, paint);
        }

        // a panel with the top left and bottom right corners cut off
        private void cut(float x, float y, float r, float b, float k, int color) {
            Path p = new Path();
            p.moveTo(x + k, y); p.lineTo(r, y); p.lineTo(r, b - k);
            p.lineTo(r - k, b); p.lineTo(x, b); p.lineTo(x, y + k); p.close();
            paint.setColor(color);
            c.drawPath(p, paint);
        }

        @Override protected void onDraw(Canvas canvas) {
            c = canvas;
            float fill = Math.max((float) getWidth() / art.getWidth(), (float) getHeight() / art.getHeight());
            float w = art.getWidth() * fill, h = art.getHeight() * fill;
            c.drawBitmap(art, null, new RectF((getWidth() - w) / 2, (getHeight() - h) / 2,
                    (getWidth() + w) / 2, (getHeight() + h) / 2), paint);
            c.drawColor(0x8c070914);
            scale = Math.min(getWidth() / 1110f, getHeight() / 649f);
            left = (getWidth() - 1110 * scale) / 2;
            top = (getHeight() - 649 * scale) / 2;
            c.translate(left, top);
            c.scale(scale, scale);

            rect(0, 0, 1110, 57, 0xd9070914);
            c.drawBitmap(logo, null, new RectF(16, 3, 16 + 50f * logo.getWidth() / logo.getHeight(), 53), paint);
            text("HOME", 248, 29, 17, WHITE, true, true);
            rect(230, 53, 270, 56, RED);
            text("DISCORD", 345, 29, 17, MUTED, true, true);
            text("SETTINGS", 451, 29, 17, MUTED, true, true);
            text("SQUAD", 551, 29, 17, MUTED, true, true);
            cut(603, 10, 716, 41, 10, 0xff15233d);
            text("\u25C6 " + diamonds, 614, 31, 16, 0xff6fd3ff, false, true);
            text("+", 697, 32, 22, RED, false, true);
            text("LOG OUT", 763, 29, 15, MUTED, true, true);
            text("\u25CF " + (connected ? "Connected" : "Offline"), 835, 30, 14, connected ? GREEN : MUTED, false, false);

            text("THE ZONE IS OPEN AGAIN", 50, 135, 17, RED, false, true);
            text("DROP IN.", 50, 213, 72, WHITE, false, true);
            text("SURVIVE.", 50, 281, 72, WHITE, false, true);
            cut(40, 307, 273, 352, 16, PANEL);
            if (!online.isEmpty()) text("\u25CF", 64, 336, 14, GREEN, false, false);
            text(online.isEmpty() ? "Connecting..." : online + (online.equals("1") ? " survivor online" : " survivors online"),
                    88, 336, 17, WHITE, false, true);

            String[] titles = {"WELCOME", "PATCH NOTES", "GAME DETAILS"};
            String[] bodies = {"Welcome to FL84 Rebirth,\nsurvivor!", "- New: diamond balance and\nvoucher codes",
                    "Testing phase.\nThe launcher is open for\ntesting."};
            for (int i = 0; i < 3; i++) {
                float x = 48 + i * 216;
                cut(x, 443, x + 204, 625, 16, PANEL);
                rect(x + 14, 455, x + 42, 458, RED);
                text(titles[i], x + 14, 477, 14, RED, false, true);
                String[] lines = bodies[i].split("\n");
                for (int n = 0; n < lines.length; n++) text(lines[n], x + 14, 503 + n * 18, 13, WHITE, false, false);
            }
            text("VIEW ALL  >>", 278, 614, 13, MUTED, false, true);

            cut(851, 73, 1103, 531, 18, PANEL);
            paint.setColor(RED);
            c.drawCircle(890, 112, 23, paint);
            String me = myName.isEmpty() ? "Survivor" : myName;
            text(me.substring(0, 1).toUpperCase(), 890, 119, 22, WHITE, true, true);
            text(me, 928, 108, 18, WHITE, false, true);
            text(connected ? "Online" : "Offline", 928, 128, 12, connected ? GREEN : MUTED, false, false);
            rect(867, 149, 1088, 150, 0x44ffffff);
            text("FRIENDS", 869, 171, 14, WHITE, false, true);
            cut(867, 183, 1032, 216, 8, 0xff05060f);
            text("Username", 878, 204, 13, MUTED, false, false);
            cut(1037, 183, 1088, 215, 8, RED);
            text("ADD", 1062, 205, 14, WHITE, true, true);
            List<String[]> list = friends;
            if (list.isEmpty()) {
                text("No friends yet. Add someone by", 869, 261, 13, MUTED, false, false);
                text("their username.", 869, 278, 13, MUTED, false, false);
            }
            for (int i = 0; i < Math.min(6, list.size()); i++) {
                String[] f = list.get(i);
                float y = 250 + i * 44;
                text(f[1], 869, y, 15, WHITE, false, true);
                String state = f[0].equals("on") ? "Online" : f[0].equals("off") ? "Offline"
                        : f[0].equals("req") ? "Tap to accept" : "Request sent";
                text(state, 869, y + 17, 11, f[0].equals("on") ? GREEN : MUTED, false, false);
                text("\u00D7", 1074, y + 8, 22, MUTED, true, false);
            }

            cut(766, 554, 829, 617, 10, 0xff161d33);
            text("\u25A3", 797, 596, 30, WHITE, true, false);
            cut(842, 554, 1071, 617, 12, busy ? 0xff424959 : RED);
            text(busy ? "LOADING..." : "PLAY", 956, 596, 30, WHITE, true, true);
            text(status.length() > 48 ? status.substring(0, 48) + "..." : status, 956, 640, 12, WHITE, true, false);
            text("Unofficial fan project. Not affiliated with Farlight Games.", 48, 642, 11, MUTED, false, false);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            float x = (e.getX() - left) / scale, y = (e.getY() - top) / scale;
            if (y < 57) {
                if (x > 300 && x < 395) discord();
                else if (x > 400 && x < 505) settings();
                else if (x > 515 && x < 590) info("Squad", "Squad is only in the PC launcher for now.");
                else if (x > 600 && x < 720) ask("Redeem a voucher code", code -> friend("redeem_voucher", code));
                else if (x > 725 && x < 805) logOut();
            } else if (x > 842 && x < 1071 && y > 554 && y < 620) play();
            else if (x > 766 && x < 829 && y > 554 && y < 620) choose();
            else if (x > 264 && x < 468 && y > 443) info("Patch notes", "- New: diamond balance and voucher codes");
            else if (x > 851 && y > 180 && y < 220) ask("Add a friend by username", name -> friend("add_friend", name));
            else if (x > 851 && y > 228 && y < 500) {
                List<String[]> list = friends;
                int i = (int) ((y - 228) / 44);
                if (i < list.size()) {
                    String[] f = list.get(i);
                    if (x > 1050) friend("remove_friend", f[1]);
                    else if (f[0].equals("req")) friend("add_friend", f[1]);
                }
            }
            return true;
        }
    }
}
