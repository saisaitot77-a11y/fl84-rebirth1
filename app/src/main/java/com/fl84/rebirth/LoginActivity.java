package com.fl84.rebirth;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;
import org.json.JSONTokener;

public class LoginActivity extends Activity {
    // The publishable key is meant to ship inside apps. Never put a secret key here.
    private static final String URL_BASE = "https://jkzmdbqqkcqevctcqakb.supabase.co";
    private static final String KEY = "sb_publishable_MLZJ9iOhpt5ehvyMi-C98w_fj4oAlxu";

    private SharedPreferences prefs;
    private EditText username, email, password;
    private Button login, create;
    private TextView message;
    private String access = "";

    private static class Answer {
        final int code; final String body;
        Answer(int code, String body) { this.code = code; this.body = body; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("account", MODE_PRIVATE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(40, 24, 40, 24);
        box.setBackgroundColor(0xdd0b0a24);
        TextView title = label("Sign in", 26, 0xff35e7ff);
        box.addView(title);
        email = field(box, "Email", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        password = field(box, "Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        username = field(box, "Username (new players)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        login = button(box, "Log in", v -> submit(false));
        create = button(box, "Create account", v -> submit(true));
        message = label("", 16, 0xffeaf6ff);
        box.addView(message);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(box);
        // form on the left, so the logo in the artwork stays visible
        FrameLayout screen = new FrameLayout(this);
        ImageView art = new ImageView(this);
        art.setImageResource(R.drawable.background);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        screen.addView(art);
        int width = (int) (getResources().getDisplayMetrics().widthPixels * .44f);
        screen.addView(scroll, new FrameLayout.LayoutParams(width, -1));
        setContentView(screen);

        final String saved = prefs.getString("refresh", "");
        if (!saved.isEmpty()) work(() -> {
            Answer a = post("/auth/v1/token?grant_type=refresh_token", new JSONObject().put("refresh_token", saved), "");
            if (a.code == 200) signedIn(a.body, "");
            else say("Please log in again");
        });
    }

    private TextView label(String text, int size, int color) {
        TextView v = new TextView(this);
        v.setText(text); v.setTextSize(size); v.setTextColor(color); v.setGravity(Gravity.CENTER);
        v.setPadding(0, 12, 0, 12);
        return v;
    }

    private EditText field(LinearLayout box, String hint, int type) {
        EditText v = new EditText(this);
        v.setHint(hint); v.setInputType(type); v.setSingleLine(true);
        v.setTextColor(0xffeaf6ff); v.setHintTextColor(0xff8a8fc2);
        box.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    private Button button(LinearLayout box, String text, View.OnClickListener action) {
        Button v = new Button(this);
        v.setText(text); v.setOnClickListener(action);
        box.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    private void submit(boolean creating) {
        final String mail = email.getText().toString().trim(), pass = password.getText().toString();
        final String name = username.getText().toString().trim();
        boolean goodName = name.matches("[A-Za-z0-9_]{3,16}");
        // signed in already but no username yet: only the username is needed
        if (!access.isEmpty()) {
            if (!goodName) say("Username: 3-16 letters, numbers or _");
            else work(() -> finishSetup(name));
            return;
        }
        if (!mail.contains("@")) { say("Enter your email address"); return; }
        if (pass.length() < 6) { say("Password needs at least 6 characters"); return; }
        if (creating && !goodName) { say("Username: 3-16 letters, numbers or _"); return; }
        work(() -> {
            Answer a = post(creating ? "/auth/v1/signup" : "/auth/v1/token?grant_type=password",
                    new JSONObject().put("email", mail).put("password", pass), "");
            if (a.code == 429) { say("Too many tries. Wait a minute"); return; }
            JSONObject reply = new JSONObject(a.body);
            if (a.code != 200) say(reply.optString("msg", reply.optString("error_description",
                    reply.optString("message", "Server error " + a.code))));
            else if (!reply.has("access_token")) say("Check your email to confirm, then log in");
            else signedIn(a.body, creating ? name : "");
        });
    }

    private void signedIn(String body, String name) throws Exception {
        JSONObject reply = new JSONObject(body);
        access = reply.getString("access_token");
        prefs.edit().putString("refresh", reply.getString("refresh_token")).apply();
        finishSetup(name);
    }

    // Saves the username if one is given, then opens the launcher once the account has a profile.
    private void finishSetup(String name) throws Exception {
        if (!name.isEmpty()) {
            Answer a = post("/rest/v1/rpc/set_username", new JSONObject().put("p_name", name), access);
            String result = a.code == 200 ? String.valueOf(new JSONTokener(a.body).nextValue()) : "Could not save the username";
            if (!result.equals("ok")) { say(result); return; }
        }
        Answer a = post("/rest/v1/rpc/balance", new JSONObject(), access);
        String diamonds = a.code == 200 ? String.valueOf(new JSONTokener(a.body).nextValue()) : null;
        if (diamonds != null && diamonds.isEmpty()) { say("Choose a username, then press Log in"); return; }
        runOnUiThread(() -> {
            startActivity(new Intent(this, MainActivity.class).putExtra("diamonds", diamonds));
            finish();
        });
    }

    private interface Task { void run() throws Exception; }

    private void work(Task task) {
        login.setEnabled(false); create.setEnabled(false);
        message.setText("Connecting...");
        new Thread(() -> {
            try { task.run(); }
            catch (Exception e) { say("Cannot reach the account server"); }
            runOnUiThread(() -> { login.setEnabled(true); create.setEnabled(true); });
        }).start();
    }

    private void say(String text) { runOnUiThread(() -> message.setText(text)); }

    private static Answer post(String path, JSONObject body, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(URL_BASE + path).openConnection();
        try {
            c.setConnectTimeout(8000); c.setReadTimeout(8000);
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", KEY);
            if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
            try (OutputStream out = c.getOutputStream()) { out.write(body.toString().getBytes("UTF-8")); }
            int code = c.getResponseCode();
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                byte[] buffer = new byte[4096];
                if (in != null) for (int n; (n = in.read(buffer)) > 0; ) text.write(buffer, 0, n);
            }
            return new Answer(code, text.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
