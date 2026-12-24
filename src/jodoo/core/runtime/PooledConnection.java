package jodoo.core.runtime;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JDBC {@link Connection} proxy handed out by {@link ConnectionPool}.
 * {@code close()} returns the physical connection to the pool instead of closing it;
 * fatal connection-level errors mark the entry for eviction on return.
 */
final class PooledConnection {
    private PooledConnection() {}

    static Connection wrap(Connection physical, Runnable onClose, Runnable onBroken) {
        AtomicBoolean returned = new AtomicBoolean();
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            switch (name) {
                case "close":
                    if (returned.compareAndSet(false, true)) onClose.run();
                    return null;
                case "isClosed":
                    if (returned.get()) return true;
                    try { return (boolean) method.invoke(physical, args); }
                    catch (InvocationTargetException e) { return true; }
                case "unwrap":
                    Class<?> iface = (Class<?>) args[0];
                    if (iface.isInstance(proxy)) return proxy;
                    if (iface.isInstance(physical)) return physical;
                    return method.invoke(physical, args);
                case "isWrapperFor":
                    Class<?> wrapped = (Class<?>) args[0];
                    if (wrapped.isInstance(proxy) || wrapped.isInstance(physical)) return true;
                    return method.invoke(physical, args);
                case "prepareStatement":
                case "createStatement":
                    try {
                        Object stmt = method.invoke(physical, args);
                        return stmt == null ? null : statementProxy(stmt, method.getReturnType(), onBroken);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof SQLException se && isFatal(se)) onBroken.run();
                        throw cause;
                    }
                case "toString":
                    return "PooledConnection[" + physical + "]";
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                default:
                    try {
                        return method.invoke(physical, args);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof SQLException se && isFatal(se)) onBroken.run();
                        throw cause;
                    }
            }
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, handler);
    }

    /** Delegates a statement so fatal SQLState errors also recycle its borrowed connection. */
    private static Statement statementProxy(Object stmt, Class<?> iface, Runnable onBroken) {
        return (Statement) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface},
                (p, m, args) -> {
                    try {
                        return m.invoke(stmt, args);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof SQLException se && isFatal(se)) onBroken.run();
                        throw cause;
                    }
                });
    }

    /** Detects SQLState 08xxx and driver-level disconnect messages. */
    static boolean isFatal(SQLException e) {
        String state = e.getSQLState();
        if (state != null && state.startsWith("08")) return true;
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        return msg.contains("connection is closed") || msg.contains("connection closed")
                || msg.contains("broken pipe") || msg.contains("connection reset")
                || msg.contains("socket closed");
    }
}
