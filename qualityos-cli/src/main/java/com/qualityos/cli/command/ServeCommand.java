package com.qualityos.cli.command;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.scheduler.AgentScheduler;
import java.awt.Desktop;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** 与 gateway 共享 Web 上下文，启动 REST、SSE、管理台和定时任务。 */
@Command(name = "serve", description = "启动 HTTP 服务，供业务系统调用", mixinStandardHelpOptions = true)
public class ServeCommand implements Runnable {

  @Option(names = "--port", description = "覆盖监听端口（默认 8080）")
  private Integer port;

  @Option(names = "--host", description = "覆盖监听地址（默认 127.0.0.1）")
  private String host;

  @Option(names = "--open", description = "服务就绪后自动在默认浏览器打开 /admin/ 控制台")
  private boolean openBrowser;

  @Override
  public void run() {
    List<String> springArgs = new ArrayList<>(2);
    if (port != null) {
      springArgs.add("--server.port=" + port);
    }
    if (host != null && !host.isBlank()) {
      springArgs.add("--server.address=" + host.trim());
    }
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(QualityOsRuntime.class)
            .web(WebApplicationType.SERVLET)
            .run(springArgs.toArray(String[]::new));
    startScheduler(context);
    String actualHost = context.getEnvironment().getProperty("server.address", "127.0.0.1");
    String actualPort =
        context
            .getEnvironment()
            .getProperty("local.server.port", String.valueOf(port == null ? 8080 : port));
    String adminUrl = "http://" + actualHost + ":" + actualPort + "/admin/";
    System.out.println("Web 服务与定时调度已启动。控制台地址：" + adminUrl + "，按 Ctrl-C 退出。");
    if (openBrowser) {
      tryOpenBrowser(adminUrl);
    }
    keepAlive();
  }

  private static void tryOpenBrowser(String url) {
    try {
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
        Desktop.getDesktop().browse(URI.create(url));
      }
    } catch (Exception ignored) {
      // 无桌面环境（SSH / 容器）下静默忽略，地址已打印到控制台。
    }
  }

  /**
   * 定时任务随 {@code serve} / {@code gateway} 常驻调度（技术方案 §8.6）。
   *
   * <p>由子命令显式调用而非 Bean 自注册：三种模式共用同一装配根，Bean 自注册会让 {@code chat} 也跑起定时任务。
   */
  static void startScheduler(ConfigurableApplicationContext context) {
    context.getBean(AgentScheduler.class).registerAll();
  }

  /**
   * 常驻直到进程被终止（Ctrl-C），对齐 oryxos {@code ServeCommand.keepAlive()}。
   *
   * <p>必须显式阻塞：{@code QualityOsCli.main} 末尾是 {@code System.exit(new
   * CommandLine(...).execute(args))}，{@code run()} 返回后整机即退（实测上下文启动完成后约 50ms 就走到
   * GracefulShutdown）——Tomcat 的非守护线程顶不住一次 {@code System.exit}。阻塞后由 Spring 注册的关闭钩子接管：Ctrl-C
   * 触发钩子、上下文优雅关闭、进程退出。
   */
  static void keepAlive() {
    try {
      new CountDownLatch(1).await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
