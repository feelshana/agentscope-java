package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class Host {
    private final Settings cfg;

    Host(Settings cfg) {
        this.cfg = cfg;
    }

    record App(
            String Container,
            String Image,
            String Health,
            String Started,
            String Revision,
            String Previous,
            String PreviousRevision) {}

    private ProcessBuilder command(List<String> args) {
        var pb =
                new ProcessBuilder(args)
                        .directory(cfg.Repo().toFile())
                        .redirectError(ProcessBuilder.Redirect.DISCARD);
        pb.environment().keySet().removeIf(k -> k.matches("(?i)(http|https|all)_proxy"));
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("LC_ALL", "C");
        return pb;
    }

    private static void kill(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    @FunctionalInterface
    private interface Reader<T> {
        T read(InputStream input) throws IOException;
    }

    private static <T> FutureTask<T> drain(InputStream stream, Reader<T> reader) {
        var output =
                new FutureTask<T>(
                        () -> {
                            try (stream) {
                                return reader.read(stream);
                            }
                        });
        Thread drain = new Thread(output, "command-output");
        drain.setDaemon(true);
        drain.start();
        return output;
    }

    static final class GitFailure extends IOException {
        GitFailure(String message) {
            super(message);
        }
    }

    // Return a fixed diagnostic, never a repository URL or raw credential-helper output.
    static GitFailure gitFailure(String error) {
        String text = error.toLowerCase(Locale.ROOT);
        if (text.contains("couldn't find remote ref") || text.contains("could not find remote ref"))
            return new GitFailure("远程分支不存在，请核对完整分支名和大小写");
        if (text.contains("authentication failed")
                || text.contains("could not read username")
                || text.contains("could not read password")
                || text.contains("error: 403")) return new GitFailure("Git 认证失败，请检查发布容器的仓库凭据和权限");
        if (text.contains("could not resolve host"))
            return new GitFailure("发布容器无法解析 Git 服务器域名，请检查 DNS");
        if (text.contains("timed out") || text.contains("failed to connect"))
            return new GitFailure("发布容器连接 Git 服务器失败，请稍后重试");
        return new GitFailure("Git 读取失败，请检查远端、仓库权限和发布容器网络");
    }

    private <T> T run(List<String> args, int seconds, boolean log, Reader<T> reader)
            throws Exception {
        boolean networkGit =
                args.get(0).equals("git") && Set.of("ls-remote", "fetch").contains(args.get(1));
        var builder = command(args).redirectErrorStream(log);
        if (networkGit) builder.redirectError(ProcessBuilder.Redirect.PIPE);
        var p = builder.start();
        try {
            p.getOutputStream().close();
            var output = drain(p.getInputStream(), reader);
            var error =
                    networkGit
                            ? drain(
                                    p.getErrorStream(),
                                    in -> {
                                        byte[] bytes = in.readNBytes(8192);
                                        in.transferTo(OutputStream.nullOutputStream());
                                        return new String(bytes, StandardCharsets.UTF_8);
                                    })
                            : null;
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                if (networkGit) throw new GitFailure("发布容器访问 Git 超时（" + seconds + " 秒），请稍后重试");
                throw new IOException("Command timed out: " + args.get(0));
            }
            if (p.exitValue() != 0) {
                if (error != null) throw gitFailure(error.get(1, TimeUnit.SECONDS));
                throw new IOException("Command failed: " + args.get(0));
            }
            return output.get(1, TimeUnit.SECONDS);
        } finally {
            if (p.isAlive()) kill(p);
        }
    }

    private static String plain(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes((2 << 20) + 1);
        if (bytes.length > 2 << 20) throw new IOException("Command result too large");
        return new String(bytes, StandardCharsets.UTF_8).replaceFirst("\\n\\z", "");
    }

    ObjectNode serviceLogs(ObjectNode in) throws Exception {
        var q = ServiceLogs.query(in, app().Container(), Instant.now());
        boolean fast = !in.hasNonNull("window") && !in.hasNonNull("from");
        var page = readLogs(q, fast);
        // --tail may drop the entire interval if new output races this call.
        if (fast && !page.has("older")) page = readLogs(q, false);
        return page;
    }

    private ObjectNode readLogs(ServiceLogs q, boolean fast) throws Exception {
        var cmd = dockerCommand();
        cmd.addAll(q.args(fast));
        return run(cmd, 6, true, input -> q.read(input, fast));
    }

    private List<String> dockerCommand() {
        return new ArrayList<>(List.of("docker"));
    }

    String git(String... args) throws Exception {
        var cmd = new ArrayList<>(List.of("git"));
        Collections.addAll(cmd, args);
        int seconds =
                switch (args[0]) {
                    case "ls-remote" -> 180;
                    case "for-each-ref", "config" -> 5;
                    case "fetch" -> 600;
                    default -> 150;
                };
        return run(cmd, seconds, false, Host::plain);
    }

    String gitFile(String spec) throws Exception {
        return run(
                List.of("git", "show", spec),
                10,
                false,
                in -> {
                    byte[] data = in.readNBytes((128 << 10) + 1);
                    if (data.length > 128 << 10) throw new IOException("Preview too large");
                    return new String(data, StandardCharsets.UTF_8);
                });
    }

    String docker(String... args) throws Exception {
        var cmd = dockerCommand();
        Collections.addAll(cmd, args);
        return run(cmd, 3, false, Host::plain);
    }

    static Path regular(Path base, String relative) throws IOException {
        Path file = base.resolve(relative);
        if (!file.normalize().equals(file)
                || !file.startsWith(base)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || !file.toRealPath().equals(base.toRealPath().resolve(relative)))
            throw new IOException("Unavailable file");
        return file;
    }

    static String small(Path base, String relative) {
        try (var in = Files.newInputStream(regular(base, relative), LinkOption.NOFOLLOW_LINKS)) {
            var data = in.readNBytes(8193);
            return data.length > 8192 ? "" : new String(data, StandardCharsets.UTF_8).strip();
        } catch (IOException ex) {
            return "";
        }
    }

    static Map<String, String> env(Path base, String relative) {
        Map<String, String> map = new HashMap<>();
        small(base, relative)
                .lines()
                .forEach(
                        line -> {
                            int i = line.indexOf('=');
                            if (i > 0) map.put(line.substring(0, i), line.substring(i + 1));
                        });
        return map;
    }

    App app() throws Exception {
        String id =
                docker(
                        "ps",
                        "-q",
                        "--filter",
                        "label=com.docker.compose.project=dataagent66-formal-app",
                        "--filter",
                        "label=com.docker.compose.service=app");
        if (!id.matches("[a-f0-9]{12,64}")) throw new IOException("Formal container not found");
        String label = "{{index .Config.Labels \"org.opencontainers.image.revision\"}}";
        String[] f =
                docker(
                                "inspect",
                                "--format",
                                "{{index .Config.Labels \"dataagent.rehearsal.app\"}} {{.Image}} {{.State.Health.Status}} {{.State.StartedAt}} "
                                        + label,
                                id)
                        .split("\\s+");
        if (f.length != 5
                || !f[0].equals(cfg.Base().toString())
                || !f[1].matches(IMAGE)
                || !f[4].matches(SHA)) throw new IOException("Unexpected container");
        String[] pair = small(cfg.Build(), "rollback-pair").split("\\s+");
        if (pair.length == 2
                && pair[0].equals(f[1])
                && pair[1].matches(IMAGE)
                && !pair[1].equals(f[1])
                && pair[1].equals(small(cfg.Base(), "previous-image.txt"))) {
            try {
                String rev = docker("image", "inspect", "--format", label, pair[1]);
                if (rev.matches(SHA)) return new App(id, f[1], f[2], f[3], f[4], pair[1], rev);
            } catch (IOException ignored) {
                /* No verified rollback target. */
            }
        }
        return new App(id, f[1], f[2], f[3], f[4], "", "");
    }

    // The same open file descriptor must survive exec into deploy-formal.sh.
    private static final String LOCKED_SCRIPT =
            """
  set -e
  lock="$DATAAGENT_FORMAL_APP_DIR/.deploy.lock"
  test ! -L "$lock"
  exec 3>>"$lock"
  flock -n 3
  echo READY
  IFS= read -r DATAAGENT_WEB_SHA
  export DATAAGENT_WEB_SHA
  exec bash "$DATAAGENT_RELEASE_CONTROL/docker/deploy-formal.sh" >/dev/null 2>&1
  """;

    static final class Release implements AutoCloseable {
        private final Process process;

        Release(Process process) {
            this.process = process;
        }

        int execute(String head) throws Exception {
            if (!head.matches(SHA)) throw new IOException("Invalid revision");
            try (var in = process.getOutputStream()) {
                in.write((head + "\n").getBytes(StandardCharsets.US_ASCII));
            }
            return process.waitFor();
        }

        @Override
        public void close() {
            try {
                process.getOutputStream().close();
                process.getInputStream().close();
            } catch (IOException ignored) {
                /* The child may have exited. */
            }
        }
    }

    Release lock(String id, String action, String branch, String image, String previous)
            throws IOException {
        var pb = command(List.of("bash", "-c", LOCKED_SCRIPT));
        var env = pb.environment();
        env.put("DATAAGENT_FORMAL_APP_DIR", cfg.Base().toString());
        env.put("DATAAGENT_BUILD_ROOT", cfg.Build().toString());
        env.put("DATAAGENT_DOCKER_SUDO", "false");
        env.put("DATAAGENT_RELEASE_CONTROL", cfg.Control().toString());
        env.put("DATAAGENT_WEB_REPO", cfg.Repo().toString());
        env.put("DATAAGENT_WEB_ID", id);
        env.put("DATAAGENT_WEB_ACTION", action);
        env.put("DATAAGENT_WEB_BRANCH", branch);
        env.put("DATAAGENT_WEB_OLD", image);
        env.put("DATAAGENT_WEB_PREVIOUS", previous);
        var p = pb.start();
        try {
            if (!"READY".equals(p.inputReader().readLine()))
                throw new ReleaseServer.Failure(409, "命令行正在发布或无法取得发布锁");
            return new Release(p);
        } catch (Exception ex) {
            kill(p);
            throw ex;
        }
    }
}
