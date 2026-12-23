package dev.xkotelek.quickshop.util;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// Reads what the server logs on the current thread while a delivery command runs, so the feedback of a vanilla
// command sent from the console can be checked for a failure on Spigot. The lines still reach the console as
// before. It works through reflection on log4j2 (the server's logger since 1.13) and is simply off where that
// is not available: then nothing is read and every command counts as working.
final class ConsoleCapture implements InvocationHandler {
    static final String NAME = "quickshop-command-feedback";

    private final ThreadLocal<List<String>> lines = new ThreadLocal<>();
    private final Object root;
    private final Object appender;
    private final Method remove;
    private final Method message;
    private final Method formatted;
    private final Object started;

    private ConsoleCapture(Object root, Class<?> appenderType, Method remove, Method message, Method formatted, Object started) {
        this.root = root;
        this.remove = remove;
        this.message = message;
        this.formatted = formatted;
        this.started = started;
        this.appender = Proxy.newProxyInstance(appenderType.getClassLoader(), new Class<?>[]{appenderType}, this);
    }

    // Returns null when log4j2 core is not the server's logger.
    @SuppressWarnings({"unchecked", "rawtypes"})
    static ConsoleCapture install(ClassLoader loader) {
        try {
            Class<?> manager = Class.forName("org.apache.logging.log4j.LogManager", true, loader);
            Class<?> coreLogger = Class.forName("org.apache.logging.log4j.core.Logger", true, loader);
            Class<?> appenderType = Class.forName("org.apache.logging.log4j.core.Appender", true, loader);
            Class<?> eventType = Class.forName("org.apache.logging.log4j.core.LogEvent", true, loader);
            Class<?> messageType = Class.forName("org.apache.logging.log4j.message.Message", true, loader);
            Class<? extends Enum> stateType = (Class<? extends Enum>) Class.forName("org.apache.logging.log4j.core.LifeCycle$State", true, loader);
            Object root = manager.getMethod("getRootLogger").invoke(null);
            if (!coreLogger.isInstance(root)) return null;
            ConsoleCapture capture = new ConsoleCapture(root, appenderType, coreLogger.getMethod("removeAppender", appenderType),
                    eventType.getMethod("getMessage"), messageType.getMethod("getFormattedMessage"), Enum.valueOf(stateType, "STARTED"));
            coreLogger.getMethod("addAppender", appenderType).invoke(root, capture.appender);
            return capture;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    void uninstall() {
        try {
            remove.invoke(root, appender);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    void begin() {
        lines.set(new ArrayList<String>());
    }

    // The lines logged on this thread since begin().
    List<String> end() {
        List<String> captured = lines.get();
        lines.remove();
        return captured == null ? Collections.<String>emptyList() : captured;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        int count = args == null ? 0 : args.length;
        if ("append".equals(name) && count == 1) {
            List<String> captured = lines.get();
            if (captured != null && captured.size() < 64) {
                try {
                    Object text = formatted.invoke(message.invoke(args[0]));
                    if (text != null) captured.add(text.toString());
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            }
            return null;
        }
        if ("getName".equals(name) || "toString".equals(name)) return NAME;
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name) && count == 1) return proxy == args[0];
        if ("isStarted".equals(name) || "ignoreExceptions".equals(name)) return Boolean.TRUE;
        if ("getState".equals(name)) return started;
        Class<?> type = method.getReturnType();
        if (type == boolean.class) return "stop".equals(name) ? Boolean.TRUE : Boolean.FALSE;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}
