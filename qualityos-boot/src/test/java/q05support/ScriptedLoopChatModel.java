package q05support;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * 脚本化模型（PRD-Q05 验收专用）：按「prompt 里已经出现过几轮工具结果」决定下一轮动作。
 *
 * <p>为什么不用 {@code MockChatModel}：那个模型固定只跑一轮工具就收尾，而 TC-Q05-01 要验证的恰恰是 <b>超过 10
 * 轮</b>的长任务。这里只把「模型」换成脚本，{@code ReActLoop} / {@code ToolExecutor} / 轮数上限 / 审计全部走真实路径。
 *
 * <p>判定只看 prompt 文本（无实例状态），因此可安全并发：同一批服务跑多个会话时行为确定。
 *
 * @param toolName 要调用的只读工具名
 * @param rounds 需要连续调用的轮数；达到后返回终态文本
 */
final class ScriptedLoopChatModel implements ChatModel {

  private final String toolName;
  private final int rounds;
  private final AtomicInteger calls = new AtomicInteger();

  ScriptedLoopChatModel(String toolName, int rounds) {
    this.toolName = toolName;
    this.rounds = rounds;
  }

  @Override
  public ChatResponse call(Prompt prompt) {
    calls.incrementAndGet();
    int observed = observedResults(prompt);
    if (observed >= rounds) {
      return text("已完成 " + observed + " 轮只读检查。");
    }
    return toolCall(observed + 1);
  }

  /**
   * 已完成的工具轮数。
   *
   * <p>必须<b>只数结构化消息里 {@code TOOL} 角色的条目</b>：拍平文本同时包含「工具定义」与「历史消息」两处 {@code Tool[...]}
   * 字样，文本计数会把声明也算进去，轮数直接偏大（实测 12 轮跑出 15 条审计）。
   */
  private static int observedResults(Prompt prompt) {
    int count = 0;
    for (Message message : prompt.getInstructions()) {
      if (message instanceof ToolResponseMessage response) {
        count += response.getResponses().size();
      }
    }
    return count;
  }

  /** 本次脚本执行过的模型调用次数（测试断言用）。 */
  int calls() {
    return calls.get();
  }

  private static ChatResponse toolCall(int round) {
    AssistantMessage message =
        AssistantMessage.builder()
            .content("")
            .toolCalls(
                List.of(
                    new AssistantMessage.ToolCall(
                        "q05-call-" + round,
                        "function",
                        "echo_probe",
                        "{\"probe\":\"" + round + "\"}")))
            .build();
    return new ChatResponse(List.of(new Generation(message)), metadata());
  }

  private static ChatResponse text(String reply) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))), metadata());
  }

  /** 恒定 usage：让 llm_calls 的 token 列在脚本流程里也有值。 */
  private static ChatResponseMetadata metadata() {
    return ChatResponseMetadata.builder().usage(new DefaultUsage(3, 2)).build();
  }
}
