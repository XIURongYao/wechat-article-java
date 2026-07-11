package com.dashuyu.wechat.model;

/**
 * 扫码登录状态
 */
public class LoginStatus {

    /** 登录状态 */
    private String state; // "waiting" | "logged_in" | "expired" | "error"

    /** 状态描述 */
    private String message;

    /** 登录会话ID */
    private String sessionId;

    /** Cookie字符串（登录成功时有值） */
    private String cookies;

    /** 后台token（登录成功时有值） */
    private String token;

    public LoginStatus() {}

    public static LoginStatus waiting(String sessionId) {
        LoginStatus s = new LoginStatus();
        s.state = "waiting";
        s.sessionId = sessionId;
        s.message = "请扫描二维码";
        return s;
    }

    public static LoginStatus loggedIn(String sessionId, String cookies, String token) {
        LoginStatus s = new LoginStatus();
        s.state = "logged_in";
        s.sessionId = sessionId;
        s.cookies = cookies;
        s.token = token;
        s.message = "登录成功";
        return s;
    }

    public static LoginStatus expired(String sessionId) {
        LoginStatus s = new LoginStatus();
        s.state = "expired";
        s.sessionId = sessionId;
        s.message = "二维码已过期";
        return s;
    }

    public static LoginStatus error(String sessionId, String msg) {
        LoginStatus s = new LoginStatus();
        s.state = "error";
        s.sessionId = sessionId;
        s.message = msg;
        return s;
    }

    // getters / setters
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getCookies() { return cookies; }
    public void setCookies(String cookies) { this.cookies = cookies; }
    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
}
