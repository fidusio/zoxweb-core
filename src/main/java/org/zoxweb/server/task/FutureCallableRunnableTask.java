package org.zoxweb.server.task;

import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.shared.task.CallableConsumer;
import org.zoxweb.shared.task.ConsumerCallback;
import org.zoxweb.shared.task.ExceptionCallback;
import org.zoxweb.shared.util.Cancellable;
import org.zoxweb.shared.util.SUS;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class FutureCallableRunnableTask<V>
        implements TaskExecutor, Future<V>, Cancellable {

    public static final LogWrapper log = new LogWrapper(FutureCallableRunnableTask.class).setEnabled(false);
    private final Callable<V> callable;
    private final Runnable runnable;
    final TaskEvent taskEvent;
    private V result = null;
    private final boolean isFuture;
    final AtomicBoolean pendingExecution = new AtomicBoolean(true);
    // WAITING -> RUNNING -> DONE (-> RUNNING again for a repeated task), or WAITING -> CANCELLED
    private final AtomicInteger state = new AtomicInteger(WAITING);
    private volatile String marker = null;


    FutureCallableRunnableTask(TaskEvent te) {
        SUS.checkIfNulls("TaskEvent can't be null", te);
        callable = null;
        runnable = null;
        isFuture = false;
        this.taskEvent = te;
    }

    FutureCallableRunnableTask(Callable<V> callable, Object source) {
        SUS.checkIfNulls("Callable can't be null", callable);
        this.callable = callable;
        this.runnable = null;
        this.isFuture = true;
        taskEvent = new TaskEvent(source,
                (callable instanceof CallableConsumer) ? ((CallableConsumer<V>) callable).isStackTraceEnabled() : true,
                this);
    }

    FutureCallableRunnableTask(Runnable runnable, V result, boolean isFuture, Object source) {
        SUS.checkIfNulls("Runnable can't be null", runnable);
        this.callable = null;
        this.runnable = runnable;
        this.result = result;
        this.isFuture = isFuture;
        taskEvent = new TaskEvent(source, true, this);
    }

    @Override
    public void setMarker(String marker) {
        this.marker = marker;
    }
    @Override
    public String getMarker() {
        return marker;
    }

    /**
     * @param event task event to be executed
     */
    @Override
    public void executeTask(TaskEvent event)
            throws Exception {

        if (isCancelled())
            return;

        // claim the task: one compareAndSet decides between this worker and cancel()
        if (!state.compareAndSet(WAITING, RUNNING)) {
            if (state.get() == CANCELLED)
                return;
            // repeated run: the state was DONE
            state.set(RUNNING);
        }

        if (isFuture) {
            synchronized (this) {
                try {
                    if (runnable != null)
                        runnable.run();
                    else
                        result = callable.call();
                } finally {
                    notifyAll();
                }
            }
        } else if (runnable != null)
            runnable.run();
        else
            taskEvent.getTaskExecutor().executeTask(taskEvent);
    }


    @Override
    public boolean isRunning() {
        return state.get() == RUNNING;
    }

    /**
     * @param event
     */
    @Override
    public void finishTask(TaskEvent event) {
        if(!isCancelled()) {
            if (callable != null) {
                if (event.getExecutionException() != null) {
                    // if there was an exception while call
                    if (callable instanceof ExceptionCallback) {
                        ((ConsumerCallback<V>) callable).exception(event.getExecutionException());
                    }
                } else if (callable instanceof Consumer) {
                    ((Consumer<V>) callable).accept(result);
                }
            }
        }
        pendingExecution.set(false);
        state.compareAndSet(RUNNING, DONE);
    }


    /**
     * @param mayInterruptIfRunning {@code true} if the thread executing this
     *                              task should be interrupted; otherwise, in-progress tasks are allowed
     *                              to complete
     * @return
     */
    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        return cancelIfWaiting();
    }

    /**
     * Cancel the task if it has not started yet.
     *
     * @return true if the task was cancelled, false if it already started, finished or was cancelled
     */
    final boolean cancelIfWaiting() {
        // only a task that has not started can be cancelled
        if (!state.compareAndSet(WAITING, CANCELLED))
            return false;

        // wake the threads blocked in get()
        synchronized (this) {
            notifyAll();
        }
        return true;
    }

    /**
     * @return true if canceled
     */
    @Override
    public boolean cancel() {
        return cancelIfWaiting();
    }

    /**
     * @return
     */
    @Override
    public boolean isCancelled() {
        return state.get() == CANCELLED;
    }

    /**
     * @return
     */
    @Override
    public boolean isDone() {
        // this will cause error
        return isCancelled() || (taskEvent.execCount() != 0 && !pendingExecution.get());
    }

    /**
     * @return
     * @throws InterruptedException
     * @throws ExecutionException
     */
    public V get() throws InterruptedException, ExecutionException {
        synchronized (this) {
            if (!isDone()) {
                wait();
            }
        }

        if (isCancelled())
            throw new CancellationException();

        if (taskEvent.getExecutionException() != null) {
            throw new ExecutionException(taskEvent.getExecutionException());
        }

        return result;
    }

    /**
     * @param timeout the maximum time to wait
     * @param unit    the time unit of the timeout argument
     * @return
     * @throws InterruptedException
     * @throws ExecutionException
     * @throws TimeoutException
     */
    @Override
    public V get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
        if (log.isEnabled()) log.getLogger().info("get(timeout, timeunit)");

        synchronized (this) {
            if (!isDone()) {
                wait(unit.toMillis(timeout));
            }
            if (isCancelled())
                throw new CancellationException();
            if (!isDone())
                throw new TimeoutException("Result not available yet");
        }


        if (taskEvent.getExecutionException() != null) {
            throw new ExecutionException(taskEvent.getExecutionException());
        }

        return result;

    }
}
