package dev.lightmao.remote;

import android.content.Context;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Executor;

abstract class Remote {
    String computer;
    boolean mobileMedia;
    String lastProject, lastSession;

    void remember(Context context, String project, String session, Executor worker) {
        lastProject = project;
        lastSession = session;
    }

    static final class Failure extends IOException {
        Failure(String message) {
            super(message);
        }
    }

    static Remote pair(Context context, String code) throws Exception {
        if (code == null || code.length() > 512) throw new Failure("配对码无效");
        code = code.trim();
        if (code.startsWith("LM2|")) return InternetRemote.pairInternet(context, code);
        return new LanRemote(code);
    }

    abstract JSONObject call(String action, String... fields) throws Exception;
}
