package org.zoxweb.shared.session;

public interface SessionActionResult {
    String    sessionId();
    boolean   success();
    String    message();
    Throwable error();
}
