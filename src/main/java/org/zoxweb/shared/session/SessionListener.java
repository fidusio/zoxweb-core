package org.zoxweb.shared.session;

public interface SessionListener {
    void sessionOpened(SessionInfo session);
    void sessionClosed(SessionInfo session);
}
