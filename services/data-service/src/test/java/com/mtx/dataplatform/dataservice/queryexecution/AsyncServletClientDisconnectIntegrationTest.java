package com.mtx.dataplatform.dataservice.queryexecution;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncServletClientDisconnectIntegrationTest {

    @Test
    void shouldRecordAsyncLifecycleEventsAroundClientDisconnectAndResponseWrite() throws Exception {
        CountDownLatch asyncHandlerEntered = new CountDownLatch(1);
        CountDownLatch allowResponseWrite = new CountDownLatch(1);
        CountDownLatch terminalEventObserved = new CountDownLatch(1);
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicReference<AsyncContext> asyncContextRef = new AtomicReference<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();

        Path baseDirectory = Files.createTempDirectory("servlet-async-disconnect-probe-");
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDirectory.toString());
        tomcat.setPort(0);
        var connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");

        try {
            Context context = tomcat.addContext("", baseDirectory.toString());
            HttpServlet servlet = new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response)
                        throws ServletException, IOException {
                    AsyncContext asyncContext = request.startAsync();
                    asyncContext.setTimeout(10_000);
                    asyncContextRef.set(asyncContext);
                    asyncContext.addListener(new AsyncListener() {
                        @Override
                        public void onComplete(AsyncEvent event) {
                            record("onComplete", events);
                            terminalEventObserved.countDown();
                        }

                        @Override
                        public void onTimeout(AsyncEvent event) {
                            record("onTimeout", events);
                            terminalEventObserved.countDown();
                        }

                        @Override
                        public void onError(AsyncEvent event) {
                            Throwable failure = event.getThrowable();
                            record("onError:" + (failure == null ? "unknown" : failure.getClass().getSimpleName()), events);
                            terminalEventObserved.countDown();
                        }

                        @Override
                        public void onStartAsync(AsyncEvent event) {
                            record("onStartAsync", events);
                        }
                    });

                    asyncHandlerEntered.countDown();
                    executor.submit(() -> {
                        try {
                            allowResponseWrite.await();
                            // 在客户端断开后主动写出响应，观察容器是否只在此阶段暴露 I/O 错误。
                            response.getOutputStream().write("async-completed".getBytes(StandardCharsets.UTF_8));
                            response.flushBuffer();
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            record("worker-interrupted", events);
                        } catch (IOException exception) {
                            record("response-write-IOException:" + exception.getClass().getSimpleName(), events);
                        } finally {
                            try {
                                asyncContext.complete();
                            } catch (IllegalStateException exception) {
                                record("complete-rejected:" + exception.getClass().getSimpleName(), events);
                            }
                        }
                    });
                }
            };

            Wrapper wrapper = Tomcat.addServlet(context, "async-probe", servlet);
            wrapper.setAsyncSupported(true);
            context.addServletMappingDecoded("/async", "async-probe");

            tomcat.start();
            int port = connector.getLocalPort();

            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
                client.getOutputStream().write((
                        "GET /async HTTP/1.1\r\n"
                                + "Host: 127.0.0.1\r\n"
                                + "Connection: close\r\n\r\n"
                ).getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().flush();

                assertThat(asyncHandlerEntered.await(5, TimeUnit.SECONDS))
                        .as("异步 Servlet 应已启动异步请求并进入等待阶段")
                        .isTrue();

                // 发送 RST，模拟客户端在异步工作仍被闸门阻塞时主动断开。
                client.setSoLinger(true, 0);
            }

            Thread.sleep(300);
            List<String> eventsBeforeResponseWrite = List.copyOf(events);
            System.out.println("ASYNC_DISCONNECT_EVENTS_BEFORE_RESPONSE_WRITE=" + eventsBeforeResponseWrite);

            // 保留容器在响应写出前实际产生的事件，不预先把事件解释为客户端断开。
            allowResponseWrite.countDown();

            assertThat(terminalEventObserved.await(5, TimeUnit.SECONDS))
                    .as("异步请求应最终产生可观察的终止生命周期事件")
                    .isTrue();
            System.out.println("ASYNC_DISCONNECT_ALL_EVENTS=" + List.copyOf(events));
            assertThat(asyncContextRef.get()).isNotNull();
        } finally {
            allowResponseWrite.countDown();
            executor.shutdownNow();
            try {
                tomcat.stop();
            } finally {
                tomcat.destroy();
            }
        }
    }

    @Test
    void shouldReportAsyncTimeoutAsTimeoutRatherThanClientDisconnect() throws Exception {
        CountDownLatch timeoutObserved = new CountDownLatch(1);
        List<String> events = new CopyOnWriteArrayList<>();
        Path baseDirectory = Files.createTempDirectory("servlet-async-timeout-probe-");
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDirectory.toString());
        tomcat.setPort(0);
        var connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");

        try {
            Context context = tomcat.addContext("", baseDirectory.toString());
            HttpServlet servlet = new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                    AsyncContext asyncContext = request.startAsync();
                    asyncContext.setTimeout(100);
                    asyncContext.addListener(new AsyncListener() {
                        @Override
                        public void onComplete(AsyncEvent event) {
                            record("onComplete", events);
                        }

                        @Override
                        public void onTimeout(AsyncEvent event) {
                            record("onTimeout", events);
                            timeoutObserved.countDown();
                            event.getAsyncContext().complete();
                        }

                        @Override
                        public void onError(AsyncEvent event) {
                            record("onError", events);
                        }

                        @Override
                        public void onStartAsync(AsyncEvent event) {
                            record("onStartAsync", events);
                        }
                    });
                }
            };

            Wrapper wrapper = Tomcat.addServlet(context, "async-timeout-probe", servlet);
            wrapper.setAsyncSupported(true);
            context.addServletMappingDecoded("/timeout", "async-timeout-probe");
            tomcat.start();

            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress("127.0.0.1", connector.getLocalPort()), 5_000);
                client.getOutputStream().write((
                        "GET /timeout HTTP/1.1\r\n"
                                + "Host: 127.0.0.1\r\n"
                                + "Connection: close\r\n\r\n"
                ).getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().flush();
                assertThat(timeoutObserved.await(5, TimeUnit.SECONDS))
                        .as("服务端异步超时应触发 onTimeout")
                        .isTrue();
            }

            System.out.println("ASYNC_TIMEOUT_EVENTS=" + List.copyOf(events));
            assertThat(events).anyMatch(event -> event.startsWith("onTimeout@"));
        } finally {
            try {
                tomcat.stop();
            } finally {
                tomcat.destroy();
            }
        }
    }

    private static void record(String event, List<String> events) {
        events.add(event + "@" + Thread.currentThread().getName() + ":" + System.nanoTime());
    }
}
