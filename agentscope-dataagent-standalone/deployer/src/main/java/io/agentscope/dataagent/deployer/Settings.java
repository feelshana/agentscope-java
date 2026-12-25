package io.agentscope.dataagent.deployer;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

record Settings(
        String Listen,
        Path SecretFile,
        Path State,
        Path Repo,
        String Origin,
        Path Control,
        Path Base,
        Path Build,
        Path DockerRoot,
        Set<String> Users,
        List<String> Branches,
        boolean Write,
        long MinFreeMiB) {
    static final JsonMapper JSON =
            JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    static final String SHA = "[a-f0-9]{40}", IMAGE = "sha256:[a-f0-9]{64}", ID = "[a-f0-9]{32}";
    static final String MAIN = "develop-2.0", MODULE = "agentscope-dataagent-standalone/";

    Settings {
        if (!DockerRoot.isAbsolute()
                || Users.isEmpty()
                || Branches.isEmpty()
                || Origin.isBlank()
                || MinFreeMiB <= 0
                || MinFreeMiB > 1L << 32)
            throw new IllegalArgumentException("Invalid release policy");
        for (String user : Users)
            if (!user.matches("[a-zA-Z0-9_.@-]{1,96}"))
                throw new IllegalArgumentException("Invalid release account");
        for (String pattern : Branches) {
            if (pattern.equals("*")) {
                if (Branches.size() != 1)
                    throw new IllegalArgumentException("Invalid branch policy");
            } else if (!valid(
                    pattern.endsWith("*")
                            ? pattern.substring(0, pattern.length() - 1) + "x"
                            : pattern)) {
                throw new IllegalArgumentException("Invalid branch policy");
            }
        }
        for (Path p : new Path[] {State, Repo, Base, Build, Control, SecretFile})
            if (!p.isAbsolute() || p.getParent() == null || !p.normalize().equals(p))
                throw new IllegalArgumentException("Invalid directory");
    }

    InetSocketAddress address() {
        if (!Set.of("0.0.0.0:18090", "127.0.0.1:18090").contains(Listen))
            throw new IllegalArgumentException("Invalid endpoint");
        return new InetSocketAddress(Listen.split(":")[0], 18090);
    }

    private static boolean valid(String name) {
        if (!name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.\\-/]{0,190}")
                || name.contains("..")
                || name.endsWith(".")
                || name.equals("HEAD")) return false;
        for (var part : name.split("/", -1))
            if (part.isEmpty() || part.startsWith(".") || part.endsWith(".lock")) return false;
        return true;
    }

    boolean allows(String branch) {
        if (!valid(branch)) return false;
        for (String pattern : Branches) {
            if (pattern.equals("*") || pattern.equals(branch)) return true;
            if (pattern.endsWith("*")
                    && branch.startsWith(pattern.substring(0, pattern.length() - 1))) return true;
        }
        return false;
    }
}
