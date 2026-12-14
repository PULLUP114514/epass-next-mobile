package cc.iccmc.epass.cast;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.Result;
import com.google.zxing.client.result.WifiParsedResult;
import com.google.zxing.client.result.WifiResultParser;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private static final int WIFI = 10, CAPTURE = 11, NOTIFY = 12;
    private CastApp app;
    private TextView status;
    private Button scan, action, manual, disconnect;
    private boolean consent;
    private final Runnable render = this::refresh;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = CastApp.get(this);
        consent = state != null && state.getBoolean("consent") && app.session != null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(24);
        panel.setPadding(padding, dp(12), padding, padding);
        scroll.addView(panel);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.epass_cast_back);
        back.setContentDescription("返回");
        TypedValue selectable = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true);
        back.setBackgroundResource(selectable.resourceId);
        back.setOnClickListener(v -> finish());
        panel.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = new TextView(this);
        title.setText("无线投屏");
        title.setTextSize(32);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(0, dp(16), 0, dp(24));
        panel.addView(title);
        status = new TextView(this);
        status.setTextSize(16);
        status.setTextColor(color(R.attr.epCastDetail));
        status.setLineSpacing(dp(3), 1f);
        status.setPadding(dp(18), dp(20), dp(18), dp(20));
        status.setBackground(shape(color(R.attr.epCastPanel), color(R.attr.epCastOutline)));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(status);
        action = button(panel, "", v -> {
            if (app.casting) ProjectionService.stop(this);
            else if (!app.ready) connect();
            else if (app.canStart()) {
                consent = true;
                refresh();
                if (Build.VERSION.SDK_INT >= 33 && !app.notificationAsked &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    app.notificationAsked = true;
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
                } else requestCapture();
            }
        });
        scan = button(panel, "扫码连接", v -> new IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("扫描配对码、热点码或设备地址码").setBeepEnabled(false)
                .setBarcodeImageEnabled(false).initiateScan());
        manual = button(panel, "手动连接", v -> manualDialog(""));
        disconnect = button(panel, "断开配对", v -> {
            app.reset();
            app.show("已断开连接，可扫描新的配对码。");
        });
        setContentView(scroll);
        if (state == null) handle(getIntent());
        refresh();
    }

    private Button button(LinearLayout layout, String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinHeight(dp(50));
        button.setText(label);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(12);
        layout.addView(button, params);
        return button;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(attr, value, true);
        return value.resourceId == 0 ? value.data : getColor(value.resourceId);
    }

    private GradientDrawable shape(int fill, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(10));
        shape.setStroke(dp(1), stroke);
        return shape;
    }

    private void style(Button button, boolean primary) {
        if (!Boolean.valueOf(primary).equals(button.getTag())) {
            boolean dark = color(android.R.attr.colorBackground) == 0xff0a0d13;
            int accent = color(android.R.attr.colorAccent);
            int fill = primary ? accent : color(R.attr.epCastPanel);
            int stroke = primary ? accent : color(R.attr.epCastOutline);
            button.setBackgroundTintList(null);
            button.setTextColor(primary ? 0xff14130f : color(android.R.attr.textColorPrimary));
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x44ffffff : 0x2414130f),
                    shape(fill, stroke), null));
            button.setTag(primary);
        }
        button.setAlpha(button.isEnabled() ? 1f : 0.55f);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handle(intent);
    }

    private boolean forwardBlePairIfNeeded(String link) {
        if (link == null || !link.startsWith(PairCode.PREFIX)) return false;
        try {
            PairCode parsed = PairCode.parse(link);
            if (!"ble".equals(parsed.mode)) return false;
        } catch (IllegalArgumentException e) {
            return false;
        }
        Intent forward = new Intent("cc.iccmc.epassnext.action.BLE_PAIR", android.net.Uri.parse(link));
        forward.setClassName(this, "cc.iccmc.epassnext.manager.MainActivity");
        forward.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            startActivity(forward);
            finish();
            return true;
        } catch (RuntimeException e) {
            app.show("无法拉起蓝牙配对页面。");
            return true;
        }
    }

    private void handle(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            String link = intent.getDataString();
            if (forwardBlePairIfNeeded(link)) return;
            if (!consent && app.accept(link)) connect();
        }
        setIntent(new Intent(this, MainActivity.class));
    }

    private void connect() {
        if (app.joinSsid != null && app.network == null) {
            String permission = Build.VERSION.SDK_INT >= 33
                    ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                String[] permissions = Build.VERSION.SDK_INT >= 33 ? new String[]{permission}
                        : new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, permission};
                requestPermissions(permissions, WIFI);
                return;
            }
        }
        app.connect();
    }

    private void requestCapture() {
        try { startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), CAPTURE); }
        catch (RuntimeException e) {
            consent = false;
            if (app.managed != null) app.reset();
            app.show("系统未允许启动屏幕共享。");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == NOTIFY) {
            if (consent && app.canStart()) requestCapture();
            else { consent = false; refresh(); }
            return;
        }
        if (request != WIFI) return;
        if (results.length > 0 && results[results.length - 1] == PackageManager.PERMISSION_GRANTED) app.connect();
        else app.show("连接热点需要系统 Wi-Fi 权限。允许后点「重试连接」。");
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CAPTURE) {
            consent = false;
            if (result == RESULT_OK && data != null && app.canStart()) {
                app.casting = true;
                app.show("正在连接无线副屏…");
                try { startForegroundService(new Intent(this, ProjectionService.class).putExtra("capture", data)); }
                catch (RuntimeException e) {
                    app.casting = false;
                    if (app.managed != null) app.reset();
                    app.show("无法启动屏幕共享服务。");
                }
            } else {
                if (app.managed != null) app.reset();
                app.show("已取消屏幕共享或设备连接已结束。");
            }
            refresh();
            return;
        }
        IntentResult scanned = IntentIntegrator.parseActivityResult(request, result, data);
        if (scanned != null && scanned.getContents() != null) scanResult(scanned.getContents());
    }

    private void scanResult(String raw) {
        if (raw.startsWith("WIFI:")) {
            WifiParsedResult wifi = new WifiResultParser().parse(new Result(raw, null, null, BarcodeFormat.QR_CODE));
            if (wifi == null || !"WPA".equals(wifi.getNetworkEncryption()) || wifi.getSsid().isEmpty()
                    || wifi.getSsid().getBytes(StandardCharsets.UTF_8).length > 32
                    || wifi.getPassword() == null || !wifi.getPassword().matches("[ -~]{8,63}")) {
                app.show("热点码无效，请扫描 ePass 的 WPA 热点码。");
                return;
            }
            app.hotspotOnly(wifi.getSsid(), wifi.getPassword());
            connect();
        } else if (raw.startsWith(PairCode.PREFIX)) {
            if (forwardBlePairIfNeeded(raw)) return;
            if (app.accept(raw)) connect();
        } else {
            try { manualDialog(PairCode.privateOrigin(raw).toString()); }
            catch (IllegalArgumentException e) { app.show("无法识别此码，请扫描 ePass 屏幕上的二维码。"); }
        }
    }

    private void manualDialog(String origin) {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(24 * getResources().getDisplayMetrics().density);
        fields.setPadding(margin, 0, margin, 0);
        EditText address = new EditText(this);
        address.setSingleLine();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("设备地址，如 http://192.168.4.1");
        address.setText(origin);
        fields.addView(address);
        EditText token = new EditText(this);
        token.setSingleLine();
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setSaveEnabled(false);
        token.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        token.setHint("32 位手动连接令牌");
        fields.addView(token);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("手动连接")
                .setMessage("手机连到 ePass 所在网络后，输入无线副屏等待页上的地址和令牌。")
                .setView(fields).setPositiveButton("连接", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String url = address.getText().toString().trim();
            if (!url.contains("://")) url = "http://" + url;
            try { PairCode.privateOrigin(url); }
            catch (IllegalArgumentException e) { address.setError("请输入私有 IPv4 设备地址"); return; }
            try { app.manual(url, token.getText().toString().trim()); }
            catch (IllegalArgumentException e) { token.setError("请输入屏幕上两行合起来的 32 位十六进制令牌"); return; }
            dialog.dismiss();
        }));
        dialog.show();
        if (!origin.isEmpty()) token.requestFocus();
    }

    private void refresh() {
        status.setText(app.inputStatus.isEmpty() ? app.message : app.message + "\n" + app.inputStatus);
        action.setText(app.casting ? "停止投屏" : app.ready ? "开始投屏" : "重试连接");
        action.setVisibility(app.casting || app.session != null || app.pending != null
                || app.joinSsid != null && app.network == null ? View.VISIBLE : View.GONE);
        action.setEnabled(!app.busy && !consent);
        scan.setEnabled(app.managed == null && !app.casting && !app.busy && !consent);
        manual.setEnabled(scan.isEnabled());
        disconnect.setVisibility(!app.casting && !consent && (app.pending != null || app.session != null || app.joinSsid != null)
                ? View.VISIBLE : View.GONE);
        style(action, true);
        style(scan, action.getVisibility() != View.VISIBLE);
        style(manual, false);
        style(disconnect, false);
    }

    @Override protected void onStart() { super.onStart(); app.observer = render; refresh(); }
    @Override protected void onStop() {
        if (app.observer == render) app.observer = null;
        if (app.managed != null && !consent && !app.casting && !isChangingConfigurations()) {
            app.reset();
            app.show("已离开投屏页面，设备热点已释放。");
        }
        super.onStop();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("consent", consent);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        if (isFinishing() && app.casting && app.managed != null) ProjectionService.stop(this);
        if (isFinishing() && !app.casting) {
            app.reset();
            app.show("请扫描 ePass 无线副屏上的配对码。");
        }
        super.onDestroy();
    }
}
