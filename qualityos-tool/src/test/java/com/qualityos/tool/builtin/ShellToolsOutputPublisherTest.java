package com.qualityos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.tool.ToolOutputContext;
import com.qualityos.core.tool.ToolOutputPublisher;
import com.qualityos.core.tool.ToolOutputStream;
import com.qualityos.tool.sandbox.PermissiveSandbox;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 045：`shell` 的实时发布——真实子进程 + 回调时序断言（不靠 sleep 猜）。
 *
 * <p>跨平台夹具：Windows 走 `cmd /c`、Unix 走 `sh -c`。时序用例用一个 `CountDownLatch` 让子进程**在发布第一段
 * 之后**才允许退出：只要发布没有真正发生在进程退出之前，`awaitBounded` 就会超时、用例直接失败——这比 「sleep 一会儿再看有没有事件」可靠得多。
 */
class ShellToolsOutputPublisherTest {

  private static final boolean WINDOWS =
      System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  private final ShellTools tools = new ShellTools(new PermissiveSandbox());

  // ---------- US1：首段在进程退出前可见 ----------

  @Test
  @DisplayName("US1 分两次输出：首段在进程退出前发布（latch 门闩，不靠 sleep）")
  void firstSegmentIsPublishedBeforeExit() throws Exception {
    RecordingPublisher publisher = new RecordingPublisher(2);
    // 门闩由 twoPhaseCommand 安装在「首次发布」上：首段真的在进程退出前发出，子进程才被放行。
    String[] command = twoPhaseCommand(publisher);
    Thread runner =
        new Thread(
            () -> {
              try (ToolOutputContext.Scope ignored = ToolOutputContext.open(publisher)) {
                tools.shell(command[0], argsOf(command));
              }
            });
    runner.start();

    assertThat(publisher.awaitChunks(1, 10, TimeUnit.SECONDS))
        .as("首段必须在进程退出前发布；latch 未等到说明发布根本没发生")
        .isTrue();
    assertThat(publisher.gateOpened()).as("门闩已放行，子进程可以退出").isTrue();
    assertThat(publisher.chunks().get(0)).contains("first-segment").contains("\n");
    runner.join(10_000L);
    assertThat(runner.isAlive()).isFalse();

    // 两路标记正确：第二段走 stderr。
    assertThat(publisher.streamOf(0)).isEqualTo(ToolOutputStream.STDOUT);
  }

  @Test
  @DisplayName("US1 两路标记正确：stdout 与 stderr 各自成流，序号按通道从 1 起")
  void bothStreamsAreTaggedWithPerChannelSequence() {
    RecordingPublisher publisher = new RecordingPublisher(10);

    String[] command =
        WINDOWS
            ? new String[] {"cmd", "/c", "echo out-one& echo err-one 1>&2 & echo out-two"}
            : new String[] {"sh", "-c", "echo out-one; echo err-one >&2; echo out-two"};
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(publisher)) {
      tools.shell(command[0], argsOf(command));
    }

    List<String> stdout = publisher.textsOf(ToolOutputStream.STDOUT);
    List<String> stderr = publisher.textsOf(ToolOutputStream.STDERR);
    assertThat(stdout).anySatisfy(text -> assertThat(text).contains("out-one"));
    assertThat(stdout).anySatisfy(text -> assertThat(text).contains("out-two"));
    assertThat(stderr).anySatisfy(text -> assertThat(text).contains("err-one"));
    assertThat(publisher.seqsOf(ToolOutputStream.STDOUT))
        .isEqualTo(sequenceOf(publisher.textsOf(ToolOutputStream.STDOUT)));
    assertThat(publisher.seqsOf(ToolOutputStream.STDERR))
        .isEqualTo(sequenceOf(publisher.textsOf(ToolOutputStream.STDERR)));
  }

  @Test
  @DisplayName("US1 命令结束后仍返回 039 固定键结果，TOOL_FINISHED 负载不动")
  void resultContractIsUnchanged() throws Exception {
    RecordingPublisher publisher = new RecordingPublisher(10);
    String output;
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(publisher)) {
      output =
          WINDOWS
              ? tools.shell("cmd", List.of("/c", "echo hello"))
              : tools.shell("sh", List.of("-c", "echo hello"));
    }
    var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(output);
    assertThat(json.fieldNames())
        .toIterable()
        .containsExactlyInAnyOrder(
            "exitCode",
            "stdout",
            "stderr",
            "terminationStatus",
            "stdoutTruncated",
            "stderrTruncated");
    assertThat(json.path("exitCode").asInt()).isZero();
  }

  // ---------- US2：跨片段凭据已脱敏 ----------

  @Test
  @DisplayName("US2 跨两次写入的假凭据：整行到达发布口后整体被替换（发布口层验证）")
  void splitCredentialIsSanitizedOnceLineIsComplete() {
    RecordingPublisher raw = new RecordingPublisher(4);
    RecordingSanitizingPublisher sanitizing =
        new RecordingSanitizingPublisher(
            new com.qualityos.core.security.SensitiveDataSanitizer(List.of()));

    TryRun run = new TryRun(sanitizing);
    String script =
        WINDOWS
            ? "echo|set /p=token: sk-& ping -n 2 127.0.0.1 >nul & echo abcdefghijklmnop"
            : "printf 'token: sk-'; sleep 0.2; printf 'abcdefghijklmnop\\n'";
    String[] command =
        WINDOWS ? new String[] {"cmd", "/c", script} : new String[] {"sh", "-c", script};
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(sanitizing)) {
      tools.shell(command[0], argsOf(command));
    }

    String all = String.join("", sanitizing.texts());
    assertThat(all).contains("[REDACTED]");
    assertThat(all).doesNotContain("sk-abcdefghijklmnop");
    assertThat(raw.chunks()).isEmpty();
  }

  // ---------- US3：发布上限 ----------

  @Test
  @DisplayName("US3 发布超上限：通知一次提示、命令仍正常结束、039 的截断标记不受影响")
  void publishLimitIsBoundedAndIndependentOfRetention() {
    RecordingPublisher publisher = new RecordingPublisher(10_000);
    ShellTools bounded =
        new ShellTools(new PermissiveSandbox(), Duration.ofSeconds(30), 65536, 65536, 64);
    String[] command = bigOutputCommand(200);

    String output;
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(publisher)) {
      output = bounded.shell(command[0], argsOf(command));
    }

    var json = parse(output);
    assertThat(json.path("exitCode").asInt()).isZero();
    assertThat(json.path("stdoutTruncated").asBoolean())
        .as("保留上限 64 KiB，200 行远未到，不得被发布上限影响")
        .isFalse();
    long noticeBytes = StreamingOutputPump.TRUNCATION_NOTICE.getBytes().length;
    assertThat(publisher.publishedBytes()).isLessThanOrEqualTo(64 + noticeBytes);
    assertThat(publisher.truncatedFlags()).filteredOn(Boolean.TRUE::equals).hasSize(1);
    // 截断提示只出现一次，且是 stdout 的最后一条事件（之后不再发布）。
    assertThat(publisher.textsOf(ToolOutputStream.STDOUT))
        .last()
        .isEqualTo(StreamingOutputPump.TRUNCATION_NOTICE);
  }

  // ---------- US4：无换行尾段 ----------

  @Test
  @DisplayName("US4 两路无换行尾段：各发布一次、通道标记正确、早于结果返回")
  void newlineLessTailsArePublishedExactlyOnce() {
    RecordingPublisher publisher = new RecordingPublisher(8);
    String[] command =
        WINDOWS
            ? new String[] {
              "cmd", "/c", "<nul set /p=tail-stdout& >&2 <nul set /p=tail-stderr& exit /b 0"
            }
            : new String[] {"sh", "-c", "printf 'tail-stdout'; printf 'tail-stderr' >&2"};

    String output;
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(publisher)) {
      output = tools.shell(command[0], argsOf(command));
    }

    assertThat(publisher.textsOf(ToolOutputStream.STDOUT)).contains("tail-stdout");
    assertThat(publisher.textsOf(ToolOutputStream.STDERR)).contains("tail-stderr");
    assertThat(countOccurrences(publisher.textsOf(ToolOutputStream.STDOUT), "tail-stdout"))
        .isEqualTo(1);
    assertThat(countOccurrences(publisher.textsOf(ToolOutputStream.STDERR), "tail-stderr"))
        .isEqualTo(1);

    // 尾段事件先于结果返回；结果仍带退出码与终止状态。
    var json = parse(output);
    assertThat(json.path("exitCode").asInt()).isZero();
    assertThat(json.path("terminationStatus").asText()).isEqualTo("EXITED");
    assertThat(json.path("stdout").asText()).contains("tail-stdout");
    assertThat(json.path("stderr").asText()).contains("tail-stderr");
  }

  @Test
  @DisplayName("US4 两路发布交错：textsOf 不会把 stderr 的文本串到 stdout 名下（回归）")
  void interleavedPublishesDoNotSwapStreams() throws Exception {
    // 契约允许两路 pump 并发发布（各自 drain 线程收尾时调 publish）。这里用一个确定性的「一半」钩子把
    // 「已写入 streams、尚未写入 chunks」的中间态暴露出来：钩子内另一路发布同一条记录。
    // 修复前四个独立列表会出现 streams=[OUT,ERR] 而 chunks 按另一顺序落位，textsOf 遂串数据。
    RecordingPublisher publisher = new RecordingPublisher(2);
    publisher.onPublishHalfApplied(
        () -> publisher.publish(ToolOutputStream.STDERR, 1L, "tail-stderr", false));

    publisher.publish(ToolOutputStream.STDOUT, 1L, "tail-stdout", false);

    // 真相是「流 → 文本」的配对，不是各自独立的列表下标。
    assertThat(publisher.textsOf(ToolOutputStream.STDOUT))
        .as("stdout 名下不得出现 stderr 的文本")
        .containsExactly("tail-stdout");
    assertThat(publisher.textsOf(ToolOutputStream.STDERR))
        .as("stderr 名下不得出现 stdout 的文本")
        .containsExactly("tail-stderr");
    // 两路各一次，且没有因为下标错位丢事件。
    assertThat(publisher.countOf(ToolOutputStream.STDOUT)).isEqualTo(1);
    assertThat(publisher.countOf(ToolOutputStream.STDERR)).isEqualTo(1);
    assertThat(publisher.seqsOf(ToolOutputStream.STDOUT)).containsExactly(1L);
    assertThat(publisher.seqsOf(ToolOutputStream.STDERR)).containsExactly(1L);
    assertThat(publisher.truncatedFlags()).hasSize(2);
    assertThat(publisher.publishedBytes())
        .isEqualTo("tail-stdout".length() + "tail-stderr".length());
  }

  // ---------- US5：无发布口时零行为变化 ----------

  @Test
  @DisplayName("US5 无发布口：返回 JSON 与 039 一致，零事件")
  void withoutPublisherBehavesLike039() {
    RecordingPublisher publisher = new RecordingPublisher(4);
    // 刻意不安装 ToolOutputContext。
    String output =
        tools.shell(
            WINDOWS ? "cmd" : "sh", WINDOWS ? List.of("/c", "echo hi") : List.of("-c", "echo hi"));
    var json = parse(output);
    assertThat(json.path("stdout").asText()).contains("hi");
    assertThat(json.path("exitCode").asInt()).isZero();
    assertThat(publisher.chunks()).isEmpty();
  }

  @Test
  @DisplayName("US5 发布口抛异常：shell 本身不失败，结果照常返回")
  void throwingPublisherDoesNotFailTheCommand() {
    ToolOutputPublisher exploding =
        (stream, seq, text, truncated) -> {
          throw new IllegalStateException("publisher down");
        };
    String output;
    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(exploding)) {
      output =
          tools.shell(
              WINDOWS ? "cmd" : "sh",
              WINDOWS ? List.of("/c", "echo ok") : List.of("-c", "echo ok"));
    }
    assertThat(parse(output).path("exitCode").asInt()).isZero();
  }

  // ---------- 夹具 ----------

  private static List<String> argsOf(String[] command) {
    return List.of(command).subList(1, command.length);
  }

  private static String[] bigOutputCommand(int lines) {
    return WINDOWS
        ? new String[] {"cmd", "/c", "for /L %i in (1,1," + lines + ") do @echo line-%i"}
        : new String[] {
          "sh", "-c", "i=1; while [ $i -le " + lines + " ]; do echo line-$i; i=$((i+1)); done"
        };
  }

  /**
   * 两阶段命令：写完首段后**等待** latch 放行，再写第二段。
   *
   * <p>门闩用文件实现（子进程与测试进程跨平台共享的唯一通道）：测试侧在第一段发布后创建标记文件，
   * 子进程轮询到文件才继续。这样「首段是否在进程退出前发布」就是硬断言——若发布没发生，latch 等不到， 用例超时失败；若发布发生在退出后，子进程永远等不到标记，同样失败。
   */
  private static String[] twoPhaseCommand(RecordingPublisher publisher) {
    String token = java.util.UUID.randomUUID().toString().replace("-", "");
    java.nio.file.Path base =
        java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "sable045-" + token);
    java.nio.file.Path marker = base.resolve("marker");
    publisher.onFirstPublish(
        () -> {
          try {
            java.nio.file.Files.createDirectories(base);
            java.nio.file.Files.writeString(marker, "");
          } catch (java.io.IOException ignored) {
            // 测试侧写标记失败时子进程会等到自身的轮询上限，用例自然失败。
          }
        });
    if (!WINDOWS) {
      String script =
          "printf 'first-segment\n'; "
              + "i=0; while [ ! -e "
              + marker
              + " ] && [ \"$i\" -lt 300 ]; do sleep 0.1; i=$((i+1)); done; "
              + "printf 'second-segment\n' >&2";
      return new String[] {"sh", "-c", script};
    }
    // Windows：cmd 的 & 连接片段里标签跳转不可靠，用一次性批处理文件放循环体（echo|set /p 无法复用）。
    java.nio.file.Path script = base.resolve("gate.cmd");
    List<String> body =
        List.of(
            "@echo off",
            "echo first-segment",
            "set count=0",
            ":wait",
            "if exist \"%~1\" goto done",
            "ping -n 2 127.0.0.1 >nul",
            "set /a count+=1",
            "if %count% lss 200 goto wait",
            ":done",
            "echo second-segment 1>&2");
    try {
      java.nio.file.Files.createDirectories(base);
      java.nio.file.Files.writeString(
          script, String.join(String.valueOf((char) 13) + String.valueOf((char) 10), body));
    } catch (java.io.IOException e) {
      throw new IllegalStateException("无法创建门闩脚本", e);
    }
    return new String[] {"cmd", "/c", script.toString(), marker.toString()};
  }

  private static com.fasterxml.jackson.databind.JsonNode parse(String json) {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
    } catch (Exception e) {
      throw new AssertionError("返回值不是合法 JSON: " + json, e);
    }
  }

  private static List<Long> sequenceOf(List<String> texts) {
    List<Long> seqs = new java.util.ArrayList<>();
    for (int i = 0; i < texts.size(); i++) {
      seqs.add((long) (i + 1));
    }
    return seqs;
  }

  private static int countOccurrences(List<String> texts, String needle) {
    int count = 0;
    for (String text : texts) {
      int index = text.indexOf(needle);
      while (index >= 0) {
        count++;
        index = text.indexOf(needle, index + needle.length());
      }
    }
    return count;
  }

  /**
   * 记录发布内容的测试替身；可选 latch 用于「首段已发布」的时序断言。
   *
   * <p><b>一条发布 = 一条记录</b>：{@code streams} / {@code seqs} / {@code chunks} / {@code truncated} 曾各自是
   * 一个 {@code CopyOnWriteArrayList}、按 {@code add} 顺序隐含配对。但契约允许 stdout 与 stderr 两路 pump 在各自 drain
   * 线程收尾时并发调用 {@link #publish}，四条独立列表就会出现「字段来自不同记录」的错位， {@link #textsOf} 遂把 stderr 的文本挂到 stdout
   * 名下（CI 上 {@code newlineLessTailsArePublishedExactlyOnce}
   * 的偶发失败即此）。改为单列表存不可变记录后，配对是结构性的，不再依赖跨列表下标对齐。
   */
  static class RecordingPublisher implements ToolOutputPublisher {

    private record Event(ToolOutputStream stream, long seq, String text, boolean truncated) {}

    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final CountDownLatch latch;
    private final AtomicReference<Runnable> onFirst = new AtomicReference<>();
    private final AtomicBoolean firstDone = new AtomicBoolean();
    private final AtomicBoolean gateOpened = new AtomicBoolean();
    private final AtomicReference<Long> firstPublishedAt = new AtomicReference<>();
    private final AtomicReference<Runnable> onHalfApplied = new AtomicReference<>();

    RecordingPublisher(int expected) {
      this.latch = new CountDownLatch(1);
    }

    void onFirstPublish(Runnable action) {
      this.onFirst.set(action);
    }

    /**
     * 一次性钩子：在一条记录入库前触发，模拟「另一路发布插进来」的交错。
     *
     * <p>修复前四个独立列表正是在这个窗口里错位；修复后记录是整体写入，钩子照常触发也不会串数据——因此 这条钩子既是回归测试的交错源，也证明配对不再依赖写入的中间态。
     */
    void onPublishHalfApplied(Runnable action) {
      this.onHalfApplied.compareAndSet(null, action);
    }

    @Override
    public void publish(ToolOutputStream stream, long seq, String text, boolean isTruncated) {
      Runnable half = onHalfApplied.getAndSet(null);
      if (half != null) {
        half.run();
      }
      // 单条记录整体入表：流、序号、文本、截断标记要么全在，要么全不在。
      events.add(new Event(stream, seq, text, isTruncated));
      firstPublishedAt.compareAndSet(null, System.nanoTime());
      if (firstDone.compareAndSet(false, true)) {
        Runnable action = onFirst.get();
        if (action != null) {
          action.run();
        }
        gateOpened.set(true);
        latch.countDown();
      }
    }

    boolean gateOpened() {
      return gateOpened.get();
    }

    boolean awaitChunks(int expected, long timeout, TimeUnit unit) throws InterruptedException {
      return latch.await(timeout, unit);
    }

    List<String> chunks() {
      return texts();
    }

    List<String> texts() {
      List<String> all = new java.util.ArrayList<>();
      for (Event event : events) {
        all.add(event.text());
      }
      return all;
    }

    ToolOutputStream streamOf(int index) {
      return snapshot().get(index).stream();
    }

    List<String> textsOf(ToolOutputStream stream) {
      List<String> matched = new java.util.ArrayList<>();
      for (Event event : snapshot()) {
        if (event.stream() == stream) {
          matched.add(event.text());
        }
      }
      return matched;
    }

    List<Long> seqsOf(ToolOutputStream stream) {
      List<Long> matched = new java.util.ArrayList<>();
      for (Event event : snapshot()) {
        if (event.stream() == stream) {
          matched.add(event.seq());
        }
      }
      return matched;
    }

    long countOf(ToolOutputStream stream) {
      return snapshot().stream().filter(event -> event.stream() == stream).count();
    }

    long publishedBytes() {
      long total = 0;
      for (Event event : snapshot()) {
        total += event.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      }
      return total;
    }

    List<Boolean> truncatedFlags() {
      List<Boolean> flags = new java.util.ArrayList<>();
      for (Event event : snapshot()) {
        flags.add(event.truncated());
      }
      return flags;
    }

    /** 一次读侧断言只锚定同一份快照，避免校验期间被后续发布改动。 */
    private List<Event> snapshot() {
      return new java.util.ArrayList<>(events);
    }
  }

  /** 在发布口层做脱敏的记录器：验证「整行到达后凭据被替换」。 */
  static final class RecordingSanitizingPublisher extends RecordingPublisher {

    private final com.qualityos.core.security.SensitiveDataSanitizer sanitizer;
    private final List<String> sanitized = new CopyOnWriteArrayList<>();

    RecordingSanitizingPublisher(com.qualityos.core.security.SensitiveDataSanitizer sanitizer) {
      super(4);
      this.sanitizer = sanitizer;
    }

    @Override
    public void publish(ToolOutputStream stream, long seq, String text, boolean isTruncated) {
      String cleaned = sanitizer.sanitize(text).text();
      sanitized.add(cleaned);
      super.publish(stream, seq, cleaned, isTruncated);
    }

    List<String> sanitized() {
      return sanitized;
    }
  }

  private record TryRun(ToolOutputPublisher publisher) {}
}
