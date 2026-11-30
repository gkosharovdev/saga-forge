package io.github.gkosharovdev.sagaforge.spring.test;

import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * A data source with no database behind it (T021 (b)): its connections accept the calls a
 * transaction manager makes and record every statement anyone prepares or executes, so a test can
 * show Saga Forge sends none.
 */
final class RecordingDataSource implements DataSource {

  private final List<String> statements = new CopyOnWriteArrayList<>();
  private final AtomicInteger connections = new AtomicInteger();

  /** The statements prepared, created or called on any connection, by method name. */
  List<String> statements() {
    return List.copyOf(statements);
  }

  /** How many connections were taken. */
  int connections() {
    return connections.get();
  }

  @Override
  public Connection getConnection() {
    connections.incrementAndGet();
    boolean[] autoCommit = {true};
    return (Connection)
        Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, args) -> {
              String name = method.getName();
              switch (name) {
                case "prepareStatement", "createStatement", "prepareCall", "nativeSQL" -> {
                  statements.add(name + (args == null || args.length == 0 ? "" : " " + args[0]));
                  throw new SQLException("no database behind this data source");
                }
                case "getAutoCommit" -> {
                  return autoCommit[0];
                }
                case "setAutoCommit" -> {
                  autoCommit[0] = (Boolean) args[0];
                  return null;
                }
                case "isWrapperFor", "isClosed", "isReadOnly" -> {
                  return false;
                }
                case "getTransactionIsolation" -> {
                  return Connection.TRANSACTION_READ_COMMITTED;
                }
                case "hashCode" -> {
                  return System.identityHashCode(proxy);
                }
                case "equals" -> {
                  return proxy == args[0];
                }
                case "toString" -> {
                  return "RecordingConnection";
                }
                default -> {
                  return null;
                }
              }
            });
  }

  @Override
  public Connection getConnection(String username, String password) {
    return getConnection();
  }

  @Override
  public PrintWriter getLogWriter() {
    return null;
  }

  @Override
  public void setLogWriter(PrintWriter out) {}

  @Override
  public void setLoginTimeout(int seconds) {}

  @Override
  public int getLoginTimeout() {
    return 0;
  }

  @Override
  public Logger getParentLogger() throws SQLFeatureNotSupportedException {
    throw new SQLFeatureNotSupportedException();
  }

  @Override
  public <T> T unwrap(Class<T> type) throws SQLException {
    throw new SQLException("not a wrapper");
  }

  @Override
  public boolean isWrapperFor(Class<?> type) {
    return false;
  }
}
