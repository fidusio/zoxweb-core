package org.zoxweb.shared.util;

public interface Cancellable {

    /** @return true if canceled */
    boolean cancel();

    /** @return true if already cancelled */
    boolean isCancelled();
}