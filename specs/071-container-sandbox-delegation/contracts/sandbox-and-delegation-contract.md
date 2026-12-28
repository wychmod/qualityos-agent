# Interface Contracts: PRD-Q06 (`071-container-sandbox-delegation`)

## 1. `AGENT.md` Frontmatter Extension

```yaml
delegation:
  allowed_delegates: [qa-planner, qa-generator, qa-healer]
  max_depth: 2          # integer 0..2, default 1
  allow_async: true     # boolean, default false
```

## 2. Container Sandbox Configuration (`application.yaml`)

```yaml
qualityos:
  sandbox:
    shell:
      backend: local    # local | docker | k8s
      docker:
        binary: docker
        image-allowlist:
          - registry.internal/qa-runner:
        default-image: registry.internal/qa-runner:jdk21
        cpus: "1.0"
        memory: "512m"
        pids-limit: 128
        user: "65534:65534"
        tmpfs-size: "64m"
        default-network: "none"
        env-networks:
          "[order:fat]": "qos-net-order-fat"  # Spring Boot relaxed binding requires bracketed keys for ':'
```

## 3. `DockerSandboxBackend` Mandatory Argv Contract

```text
docker run --rm --name qos-run-<id>
  --read-only
  --tmpfs /tmp:rw,noexec,nosuid,size=64m
  --cap-drop=ALL
  --security-opt=no-new-privileges
  --cpus=1.0
  --memory=512m
  --pids-limit=128
  --user=65534:65534
  --network=none
  -v <canonicalTaskWorkspacePath>:/workspace:rw
  -w /workspace
  <allowlistedImage>
  <commandArgv...>
```

## 4. Error & Rejection Codes
- `SANDBOX_BACKEND_UNAVAILABLE`: Docker daemon unreachable or K8s backend unconfigured (NEVER falls back to local)
- `IMAGE_NOT_ALLOWED`: requested or default image not matching `imageAllowlist` or failing `^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,255}$` (no leading `-`)
- `WORKDIR_OUTSIDE_TASK_WORKSPACE`: `TaskWorkspaceContext.current() == null` or canonical `toRealPath()` escapes active `TaskWorkspace` (including `/`, `/var/run/docker.sock`, `/etc`, `/proc`, `/sys`)
- `TARGET_AGENT_NOT_ALLOWED`: target Agent not in caller's `allowed_delegates` / `allowed_targets`
- `CYCLE_DETECTED`: existing `DelegationRejectionReason.CYCLE_DETECTED` — cross-Agent `targetProfileName` already exists in `delegationChain` (`!target.equals(parent) && chain.contains(target)`)
- `DEPTH_LIMIT_EXCEEDED`: existing `DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED` — `nextDepth > effectiveMaxDepth` (hard cap 2)
- `WRITE_REQUIRES_TASK_WORKSPACE`: mutating tool granted on child work order without an active `TaskWorkspace` (or `GIT_WORKTREE`)
