package com.mtx.dataplatform.dataservice.queryexecution;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class SynchronousServletClientDisconnectIntegrationTest {

    @Test
    void shouldNotAssumeSynchronousHandlerIsCancelledWhenClientDisconnects() throws Exception {
        CountDownLatch handlerEntered = new CountDownLatch(1);
        CountDownLatch allowHandlerToFinish = new CountDownLatch(1);
        CountDownLatch handlerExited = new CountDownLatch(1);
        AtomicBoolean handlerInterrupted = new AtomicBoolean();

        Path baseDirectory = Files.createTempDirectory("servlet-disconnect-probe-");
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDirectory.toString());
        tomcat.setPort(0);
        var connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");

        try {
            Context context = tomcat.addContext("", baseDirectory.toString());
            HttpServlet servlet = new HttpServlet() {
                @Override
                protected void doGet(
                        HttpServletRequest request,
                        HttpServletResponse response
                ) throws ServletException, IOException {
                    handlerEntered.countDown();
                    try {
                        allowHandlerToFinish.await();
                    } catch (InterruptedException exception) {
                        handlerInterrupted.set(true);
                        Thread.currentThread().interrupt();
                    }

                    try {
                        // 客户端可能已经断开；写响应只用于结束同步处理，不作为断开检测信号。
                        response.getWriter().write("completed");
                        response.flushBuffer();
                    } catch (IOException ignored) {
                        // 客户端断开后写响应失败属于响应阶段现象，不能反向证明执行期间已收到取消信号。
                    } finally {
                        handlerExited.countDown();
                    }
                }
            };
            Wrapper wrapper = Tomcat.addServlet(context, "blocking-probe", servlet);
            wrapper.setAsyncSupported(false);
            context.addServletMappingDecoded("/blocking", "blocking-probe");

            tomcat.start();
            int port = connector.getLocalPort();

            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
                client.getOutputStream().write((
                        "GET /blocking HTTP/1.1\r\n"
                                + "Host: 127.0.0.1\r\n"
                                + "Connection: close\r\n\r\n"
                ).getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().flush();

                assertThat(handlerEntered.await(5, TimeUnit.SECONDS))
                        .as("同步 Servlet Handler 应已进入阻塞区间")
                        .isTrue();

                // 使用真实 TCP 连接复现客户端在 Handler 尚未返回时主动断开。
                client.setSoLinger(true, 0);
            }

            assertThat(handlerExited.await(300, TimeUnit.MILLISECONDS))
                    .as("客户端断开不应被假定为同步 Handler 已停止")
                    .isFalse();
            assertThat(handlerInterrupted).isFalse();

            allowHandlerToFinish.countDown();

            assertThat(handlerExited.await(5, TimeUnit.SECONDS))
                    .as("释放实验闸门后 Handler 应能正常退出")
                    .isTrue();
            assertThat(handlerInterrupted)
                    .as("容器未因客户端断开自动中断同步 Handler 线程")
                    .isFalse();
        } finally {
            allowHandlerToFinish.countDown();
            try {
                tomcat.stop();
            } finally {
                tomcat.destroy();
            }
        }
    }
}
