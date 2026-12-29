package com.qualityos.tool.builtin;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 命令沙箱后端（{@code qualityos.sandbox.shell.*}）。
 *
 * <p>与白名单管理接口 {@code qualityos.sandbox.admin} 是两棵独立配置。默认 {@code backend=local}，既有进程语义不变。 {@code
 * env-networks} 的键在 YAML 里必须写成 {@code "[projectId:env]"}，否则冒号会被放松绑定拆开。
 */
@ConfigurationProperties(prefix = "qualityos.sandbox.shell")
@SuppressFBWarnings(
    value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
    justification = "确认误报：Spring Boot 绑定 Map / List 时要拿到可变集合再写入。" + "撤销条件：改为绑定后立刻折成不可变副本并改用构造器绑定。")
public class ContainerSandboxProperties {

  /** {@code local}（默认）/ {@code docker} / {@code k8s}。其它值在装配期失败关闭。 */
  private String backend = "local";

  private Docker docker = new Docker();

  public String getBackend() {
    return backend;
  }

  public void setBackend(String backend) {
    this.backend = backend;
  }

  public Docker getDocker() {
    return docker;
  }

  public void setDocker(Docker docker) {
    this.docker = docker == null ? new Docker() : docker;
  }

  /** Docker 运行参数。镜像白名单为空时，{@code backend=docker} 拒绝一切镜像。 */
  public static class Docker {

    private String binary = "docker";
    private List<String> imageAllowlist = new ArrayList<>();
    private String defaultImage = "";
    private String cpus = "1.0";
    private String memory = "512m";
    private int pidsLimit = 128;
    private String user = "65534:65534";
    private String tmpfsSize = "64m";
    private String defaultNetwork = "none";
    private Map<String, String> envNetworks = new LinkedHashMap<>();

    public String getBinary() {
      return binary;
    }

    public void setBinary(String binary) {
      this.binary = binary;
    }

    public List<String> getImageAllowlist() {
      return imageAllowlist;
    }

    public void setImageAllowlist(List<String> imageAllowlist) {
      this.imageAllowlist = imageAllowlist == null ? new ArrayList<>() : imageAllowlist;
    }

    public String getDefaultImage() {
      return defaultImage;
    }

    public void setDefaultImage(String defaultImage) {
      this.defaultImage = defaultImage;
    }

    public String getCpus() {
      return cpus;
    }

    public void setCpus(String cpus) {
      this.cpus = cpus;
    }

    public String getMemory() {
      return memory;
    }

    public void setMemory(String memory) {
      this.memory = memory;
    }

    public int getPidsLimit() {
      return pidsLimit;
    }

    public void setPidsLimit(int pidsLimit) {
      this.pidsLimit = pidsLimit;
    }

    public String getUser() {
      return user;
    }

    public void setUser(String user) {
      this.user = user;
    }

    public String getTmpfsSize() {
      return tmpfsSize;
    }

    public void setTmpfsSize(String tmpfsSize) {
      this.tmpfsSize = tmpfsSize;
    }

    public String getDefaultNetwork() {
      return defaultNetwork;
    }

    public void setDefaultNetwork(String defaultNetwork) {
      this.defaultNetwork = defaultNetwork;
    }

    public Map<String, String> getEnvNetworks() {
      return envNetworks;
    }

    public void setEnvNetworks(Map<String, String> envNetworks) {
      this.envNetworks = envNetworks == null ? new LinkedHashMap<>() : envNetworks;
    }
  }
}
