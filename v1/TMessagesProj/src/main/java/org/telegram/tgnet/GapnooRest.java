package org.telegram.tgnet;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;

/**
 * Gapnoo login and chat list over the Gapnoo REST backend.
 *
 * Connected: sending the code, verifying it, finishing sign-up for a new number,
 * and the chat list (private chats, groups, channels). Every other MTProto request
 * is answered locally with an error, so nothing is sent to Telegram's servers.
 */
public final class GapnooRest {

    public static final String API_URL = "https://web.gapnoo.ir/api/index.php?action=";
    private static final int TIMEOUT_MS = 20000;
    private static final String PREFS = "gapnoo_auth";

    // Set when a verified code belongs to a number with no account yet; used by auth.signUp.
    private static volatile String pendingSignupToken = "";

    private GapnooRest() {}

    /** Runs a request in place of MTProto. Calls back exactly once. */
    public static void send(final TLObject object, final RequestDelegate onComplete) {
        if (object instanceof TLRPC.TL_auth_sendCode) {
            final String phone = toLocalPhone(((TLRPC.TL_auth_sendCode) object).phone_number);
            new Thread(() -> {
                try {
                    if (phone == null) {
                        done(onComplete, null, error(400, "PHONE_NUMBER_INVALID"));
                        return;
                    }
                    JSONObject body = new JSONObject();
                    body.put("phone", phone);
                    int status = post("auth.request_code", body.toString(), null);
                    if (status == 200) {
                        TLRPC.TL_auth_sentCode sent = new TLRPC.TL_auth_sentCode();
                        sent.type = new TLRPC.TL_auth_sentCodeTypeSms();
                        sent.type.length = 6;
                        sent.phone_code_hash = phone;
                        sent.timeout = 60;
                        sent.flags |= TLObject.FLAG_2;
                        done(onComplete, sent, null);
                    } else if (status == 429) {
                        done(onComplete, null, error(429, "FLOOD_WAIT"));
                    } else if (status == 422) {
                        done(onComplete, null, error(400, "PHONE_NUMBER_INVALID"));
                    } else {
                        done(onComplete, null, error(500, "SEND_CODE_FAILED"));
                    }
                } catch (Exception e) {
                    done(onComplete, null, error(500, "NETWORK_ERROR"));
                }
            }, "GapnooRest").start();
            return;
        }
        if (object instanceof TLRPC.TL_auth_signIn) {
            final TLRPC.TL_auth_signIn req = (TLRPC.TL_auth_signIn) object;
            final String phone = toLocalPhone(req.phone_number);
            new Thread(() -> {
                try {
                    if (phone == null) {
                        done(onComplete, null, error(400, "PHONE_NUMBER_INVALID"));
                        return;
                    }
                    JSONObject body = new JSONObject();
                    body.put("phone", phone);
                    body.put("code", req.phone_code == null ? "" : req.phone_code);
                    JSONObject json = new JSONObject();
                    int status = post("auth.verify_code", body.toString(), json);
                    if (status == 401) {
                        done(onComplete, null, error(400, "PHONE_CODE_INVALID"));
                    } else if (status == 429) {
                        done(onComplete, null, error(429, "FLOOD_WAIT"));
                    } else if (status != 200) {
                        done(onComplete, null, error(500, "SIGN_IN_FAILED"));
                    } else if (json.optBoolean("password_required", false)) {
                        done(onComplete, null, error(401, "SESSION_PASSWORD_NEEDED"));
                    } else if (!json.optBoolean("registered", false)) {
                        pendingSignupToken = json.optString("signup_token", "");
                        done(onComplete, new TLRPC.TL_auth_authorizationSignUpRequired(), null);
                    } else {
                        JSONObject user = json.getJSONObject("user");
                        saveSession(json.optString("token", ""), user.getLong("id"));
                        done(onComplete, authorization(user, phone), null);
                    }
                } catch (Exception e) {
                    done(onComplete, null, error(500, "NETWORK_ERROR"));
                }
            }, "GapnooRest").start();
            return;
        }
        if (object instanceof TLRPC.TL_auth_signUp) {
            final TLRPC.TL_auth_signUp req = (TLRPC.TL_auth_signUp) object;
            final String phone = toLocalPhone(req.phone_number);
            final String signupToken = pendingSignupToken;
            new Thread(() -> {
                try {
                    if (phone == null || signupToken.isEmpty()) {
                        done(onComplete, null, error(400, "PHONE_CODE_EXPIRED"));
                        return;
                    }
                    JSONObject body = new JSONObject();
                    body.put("phone", phone);
                    body.put("signup_token", signupToken);
                    body.put("first_name", req.first_name == null ? "" : req.first_name);
                    body.put("last_name", req.last_name == null ? "" : req.last_name);
                    JSONObject json = new JSONObject();
                    int status = post("auth.signup", body.toString(), json);
                    if (status == 200) {
                        pendingSignupToken = "";
                        JSONObject user = json.getJSONObject("user");
                        saveSession(json.optString("token", ""), user.getLong("id"));
                        done(onComplete, authorization(user, phone), null);
                    } else if (status == 409) {
                        done(onComplete, null, error(400, "PHONE_NUMBER_OCCUPIED"));
                    } else if (status == 401) {
                        done(onComplete, null, error(400, "PHONE_CODE_EXPIRED"));
                    } else if (status == 422) {
                        done(onComplete, null, error(400, "FIRST_NAME_INVALID"));
                    } else {
                        done(onComplete, null, error(500, "SIGN_UP_FAILED"));
                    }
                } catch (Exception e) {
                    done(onComplete, null, error(500, "NETWORK_ERROR"));
                }
            }, "GapnooRest").start();
            return;
        }
        if (object instanceof TLRPC.TL_messages_getDialogs) {
            new Thread(() -> {
                try {
                    String token = savedToken();
                    if (token.isEmpty()) {
                        done(onComplete, new TLRPC.TL_messages_dialogs(), null);
                        return;
                    }
                    JSONObject json = new JSONObject();
                    int status = get("dialogs.list", token, json);
                    if (status != 200) {
                        done(onComplete, null, error(500, "DIALOGS_FAILED"));
                        return;
                    }
                    done(onComplete, dialogs(json), null);
                } catch (Exception e) {
                    done(onComplete, null, error(500, "NETWORK_ERROR"));
                }
            }, "GapnooRest").start();
            return;
        }
        // Not connected yet: answered locally, nothing leaves the device.
        done(onComplete, null, error(501, "NOT_IMPLEMENTED"));
    }

    /** The chat list: private chats, groups and channels, without messages for now. */
    private static TLRPC.TL_messages_dialogs dialogs(JSONObject json) throws Exception {
        TLRPC.TL_messages_dialogs result = new TLRPC.TL_messages_dialogs();
        JSONArray rows = json.optJSONArray("dialogs");
        if (rows == null) {
            return result;
        }
        long myId = savedUserId();
        HashSet<Long> userIds = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            long id = row.getLong("id");
            String type = row.optString("type", "group");
            boolean broadcast = row.optInt("broadcast", 0) == 1;
            boolean supergroup = row.optInt("supergroup", 0) == 1;

            TLRPC.TL_dialog dialog = new TLRPC.TL_dialog();
            dialog.notify_settings = new TLRPC.TL_peerNotifySettings();
            dialog.unread_count = row.optInt("unread", 0);
            dialog.unread_mentions_count = row.optInt("unread_mentions", 0);
            dialog.unread_reactions_count = row.optInt("unread_reactions", 0);
            dialog.read_inbox_max_id = row.optInt("last_read_id", 0);
            dialog.pinned = !row.isNull("pinned_order");

            if ("private".equals(type)) {
                // The other member; for Saved Messages (no other member) it is the user himself.
                long userId = row.isNull("other_id") ? myId : row.getLong("other_id");
                String name = text(row, row.isNull("other_name") ? "title" : "other_name");
                TLRPC.TL_peerUser peer = new TLRPC.TL_peerUser();
                peer.user_id = userId;
                dialog.peer = peer;
                if (userIds.add(userId)) {
                    TLRPC.TL_user user = new TLRPC.TL_user();
                    user.id = userId;
                    user.first_name = name;
                    user.last_name = "";
                    result.users.add(user);
                }
            } else if (broadcast || supergroup) {
                TLRPC.TL_channel channel = new TLRPC.TL_channel();
                channel.id = id;
                channel.title = text(row, "title");
                channel.broadcast = broadcast;
                channel.megagroup = supergroup;
                channel.username = row.isNull("username") ? null : row.optString("username", null);
                TLRPC.TL_peerChannel peer = new TLRPC.TL_peerChannel();
                peer.channel_id = id;
                dialog.peer = peer;
                result.chats.add(channel);
            } else {
                TLRPC.TL_chat chat = new TLRPC.TL_chat();
                chat.id = id;
                chat.title = text(row, "title");
                TLRPC.TL_peerChat peer = new TLRPC.TL_peerChat();
                peer.chat_id = id;
                dialog.peer = peer;
                result.chats.add(chat);
            }
            result.dialogs.add(dialog);
        }
        return result;
    }

    /** A text field of a row; JSON null is an empty string, not the text "null". */
    private static String text(JSONObject row, String key) {
        return row.isNull(key) ? "" : row.optString(key, "");
    }

    private static TLRPC.TL_auth_authorization authorization(JSONObject user, String phone) throws Exception {
        TLRPC.TL_user tlUser = new TLRPC.TL_user();
        tlUser.id = user.getLong("id");
        tlUser.first_name = user.optString("display_name", "");
        tlUser.last_name = "";
        tlUser.phone = user.optString("phone", phone);
        TLRPC.TL_auth_authorization auth = new TLRPC.TL_auth_authorization();
        auth.user = tlUser;
        return auth;
    }

    private static void saveSession(String token, long userId) {
        try {
            ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putString("token", token).putLong("user_id", userId).apply();
        } catch (Exception ignored) {
        }
    }

    private static String savedToken() {
        try {
            return ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString("token", "");
        } catch (Exception e) {
            return "";
        }
    }

    private static long savedUserId() {
        try {
            return ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getLong("user_id", 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /** Converts +98 912 123 4567 (or 989121234567) to the backend's 09xxxxxxxxx form. */
    static String toLocalPhone(String raw) {
        if (raw == null) return null;
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.startsWith("98") && digits.length() == 12) {
            digits = "0" + digits.substring(2);
        }
        return digits.matches("09[0-9]{9}") ? digits : null;
    }

    private static int post(String action, String json, JSONObject result) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(API_URL + action).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            return readResponse(conn, result);
        } finally {
            conn.disconnect();
        }
    }

    private static int get(String action, String token, JSONObject result) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(API_URL + action).openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            return readResponse(conn, result);
        } finally {
            conn.disconnect();
        }
    }

    /** Reads the status; when result is given, the JSON body is copied into it. */
    private static int readResponse(HttpURLConnection conn, JSONObject result) throws Exception {
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) {
            return status;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) != -1) buffer.write(chunk, 0, n);
        in.close();
        if (result != null) {
            try {
                JSONObject parsed = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                java.util.Iterator<String> keys = parsed.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    result.put(key, parsed.get(key));
                }
            } catch (Exception ignored) {
                // a body that is not JSON: the status code decides
            }
        }
        return status;
    }

    private static TLRPC.TL_error error(int code, String text) {
        TLRPC.TL_error err = new TLRPC.TL_error();
        err.code = code;
        err.text = text;
        return err;
    }

    private static void done(RequestDelegate onComplete, TLObject response, TLRPC.TL_error error) {
        if (onComplete != null) onComplete.run(response, error);
    }
}
