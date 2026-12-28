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
        env-networks: {}   # e.g. "order:fat": "qos-net-order-fat"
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
- `IMAGE_NOT_ALLOWED`: requested or default image not matching `imageAllowlist`
- `WORKDIR_OUTSIDE_TASK_WORKSPACE`: requested working directory escapes active `TaskWorkspace`
- `TARGET_AGENT_NOT_ALLOWED`: target Agent not in caller's `allowed_delegates`
- `DELEGATION_CYCLE_DETECTED`: `targetAgent` already exists in `delegation_chain`
- `DELEGATION_DEPTH_EXCEEDED`: `delegation_chain.size() >= maxDepth`
- `WRITE_REQUIRES_TASK_WORKSPACE`: mutating tool granted on child work order without an active `TaskWorkspace`
