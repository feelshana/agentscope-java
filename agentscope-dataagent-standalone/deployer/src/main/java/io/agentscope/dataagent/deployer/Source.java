package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

record Source(Settings cfg, Host host) {
    private static final Pattern RISK =
            Pattern.compile(
                    "(?i)\\.sql$|/migrations/|/jpa/|entity\\.java$|application[^/]*\\.(yml|yaml|properties)$|\\.env|/docker/|/deployer/|pom.xml$|package(-lock)?.json$");

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("Revision verification failed");
    }

    private void clean() throws Exception {
        require(
                cfg.Origin().equals(host.git("config", "--get", "remote.origin.url"))
                        && host.git("status", "--porcelain", "--ignored").isEmpty());
    }

    ObjectNode branches(boolean remote) throws Exception {
        require(cfg.Origin().equals(host.git("config", "--get", "remote.origin.url")));
        String refs =
                remote
                        ? host.git("ls-remote", "--heads", "origin")
                        : host.git(
                                "for-each-ref",
                                "--format=%(objectname)%09%(refname)",
                                "refs/remotes/origin/");
        String prefix = remote ? "\trefs/heads/" : "\trefs/remotes/origin/";
        var names = new java.util.TreeSet<String>();
        for (String line : refs.lines().toList()) {
            String[] parts = line.split(prefix, 2);
            if (parts.length == 2 && parts[0].matches(SHA) && cfg.allows(parts[1]))
                names.add(parts[1]);
        }
        var result = JSON.createObjectNode();
        var values = result.putArray("branches");
        if (names.remove(MAIN)) values.add(MAIN);
        names.forEach(values::add);
        return result;
    }

    String prepare(String action, String branch, String target) throws Exception {
        clean();
        if (action.equals("DEPLOY")) {
            require(cfg.allows(branch) && target.matches(SHA));
            // The preview pins the commit. Never build a later tip implicitly.
            host.git("checkout", "--detach", target);
        }
        String head = host.git("rev-parse", "HEAD");
        require(head.matches(SHA) && (!action.equals("DEPLOY") || head.equals(target)));
        clean();
        return head;
    }

    private void commits(ObjectNode p, String field, String data) throws IOException {
        var values = p.putArray(field);
        for (String line : data.lines().toList()) {
            require(line.length() >= 40 && line.substring(0, 40).matches(SHA));
            values.add(line);
        }
    }

    String fetchTarget(String branch) throws Exception {
        require(
                cfg.allows(branch)
                        && cfg.Origin().equals(host.git("config", "--get", "remote.origin.url")));
        String ref = "refs/remotes/origin/" + branch;
        host.git("fetch", "--no-tags", "origin", "+refs/heads/" + branch + ":" + ref);
        String target = host.git("rev-parse", "--verify", ref);
        require(target.matches(SHA));
        return target;
    }

    void compare(ObjectNode p) throws Exception {
        var app = host.app();
        String branch = p.path("Branch").asText(), base = app.Revision();
        String target = fetchTarget(branch);
        host.git("merge-base", base, target);
        String add = host.git("log", "--format=%H %s", base + ".." + target);
        String remove = host.git("log", "--format=%H %s", target + ".." + base);
        String files =
                host.git(
                        "-c",
                        "core.quotepath=false",
                        "diff",
                        "--no-renames",
                        "--name-status",
                        base,
                        target);
        if ((add + remove + files).getBytes(StandardCharsets.UTF_8).length > 256 << 10) {
            p.put("Error", "差异过大，请在仓库审核并使用 SSH 发布");
            return;
        }
        p.put("Target", target).put("Image", app.Image());
        commits(p, "Added", add);
        commits(p, "Removed", remove);
        var paths = p.putArray("Files");
        var sql = p.putObject("SQL");
        int remaining = 128 << 10;
        boolean risk = !remove.isEmpty() || !MAIN.equals(branch);
        for (String line : files.lines().toList()) {
            paths.add(line);
            String[] parts = line.split("\t", 2);
            require(parts.length == 2);
            String path = parts[1];
            risk |= RISK.matcher(path).find();
            if (!parts[0].equals("D")
                    && path.matches(MODULE + "docs/migrations/[a-zA-Z0-9_.-]+\\.sql")
                    && remaining > 0
                    && sql.size() < 10) {
                try {
                    String content = host.gitFile(target + ":" + path);
                    int size = content.getBytes(StandardCharsets.UTF_8).length;
                    if (size <= remaining) {
                        sql.put(line, content);
                        remaining -= size;
                    }
                } catch (IOException ignored) {
                    /* Preview is optional. */
                }
            }
        }
        p.put("Risk", risk).put("Approved", cfg.allows(branch)).put("Error", "");
    }
}
