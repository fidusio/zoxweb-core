package org.zoxweb.shared.task;

@FunctionalInterface
public interface RunnableWithException {
    void run() throws Exception;
}
