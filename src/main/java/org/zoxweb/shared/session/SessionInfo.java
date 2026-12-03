package org.zoxweb.shared.session;

public interface SessionInfo {
    String sessionId();
    String host();
    int    port();
    String subject();
    String title();
}
