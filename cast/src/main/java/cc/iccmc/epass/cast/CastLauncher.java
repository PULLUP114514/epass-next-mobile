package cc.iccmc.epass.cast;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Network;

public final class CastLauncher {
    private CastLauncher() {}

    public static void open(Activity activity) {
        activity.startActivity(new Intent(activity, MainActivity.class));
    }

    public static void open(Activity activity, String origin, String manualToken) {
        open(activity, origin, manualToken, null);
    }

    public static void open(Activity activity, String origin, String manualToken, Network network) {
        CastApp app = CastApp.get(activity);
        if (!app.casting && origin != null && manualToken != null) {
            try {
                app.manual(origin, manualToken, network);
            } catch (IllegalArgumentException e) {
                app.show("请扫描无线副屏的配对码，或使用等待页上的地址和令牌。");
            }
        }
        open(activity);
    }

    public static void openOnSystemNetwork(Activity activity, String origin, String token) {
        CastApp app = CastApp.get(activity);
        if (!app.casting) {
            try {
                app.useSystemNetwork(origin, token);
            } catch (IllegalArgumentException e) {
                app.show("管理连接的投屏地址或令牌无效，请重新连接设备。");
            }
        }
        open(activity);
    }

    public interface ManagedSession {
        void onFirstFrame();
        void onEnd();
    }

    public static void openManaged(Activity activity, String origin, String token, Network network, ManagedSession session) {
        CastApp app = CastApp.get(activity);
        if (app.casting) throw new IllegalStateException("已有屏幕共享正在进行");
        if (network == null) app.useSystemNetwork(origin, token);
        else app.manual(origin, token, network);
        if (app.session == null || (!app.busy && !app.ready)) {
            String reason = app.message;
            app.reset();
            throw new IllegalStateException(reason);
        }
        app.managed = session;
        try { open(activity); }
        catch (RuntimeException e) { app.reset(); throw e; }
    }

    public static void showInputStatus(Context context, ManagedSession session, String text) {
        CastApp app = CastApp.get(context);
        if (app.managed != session || !app.casting) return;
        app.inputStatus = text;
        if (app.observer != null) app.observer.run();
    }

    public static void revokeManaged(Context context, ManagedSession session) {
        CastApp app = CastApp.get(context);
        if (app.managed != session) return;
        if (app.casting) {
            app.routeFailure = "设备管理会话已结束，已停止投屏。";
            ProjectionService.stop(context);
        }
        app.reset();
        app.show("设备管理会话已结束。");
    }
}
