package com.qqai.component;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;

/**
 * 提权/自拉起型启动器（NapCat）：launcher 自己 runas 拉起 QQ，父进程可能很快退出，
 * 因此只记录“本项目发起过”，停止沿用既有“进程名 + 端口”语义。
 */
@Component
public class DetachedLauncherRuntime implements ComponentRuntime {

    private static final Logger log = LoggerFactory.getLogger(DetachedLauncherRuntime.class);

    @Override
    public ComponentModel.Started start(ComponentModel.ComponentDescriptor d) throws Exception {
        if (d.getCommand() == null || d.getCommand().isEmpty()) {
            throw new IllegalStateException("组件 " + d.getId() + " 未配置启动命令");
        }
        File workdir = resolveWorkdir(d);
        if (d.isLaunchViaExplorer()) {
            return startViaExplorer(d, workdir);
        }
        ProcessBuilder pb = new ProcessBuilder(d.getCommand());
        pb.directory(workdir);
        if (d.getEnv() != null) {
            pb.environment().putAll(d.getEnv());
        }
        pb.redirectErrorStream(true);
        pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("NUL")));
        Path logFile = Paths.get(System.getProperty("user.dir"), "logs", "components", d.getId() + ".log");
        Files.createDirectories(logFile.getParent());
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        Process p = pb.start();
        String startInstant = ProcessHandle.of(p.pid())
                .flatMap(h -> h.info().startInstant())
                .map(Instant::toString)
                .orElse(null);
        // docker start / launcher 这类命令通常很快退出：短暂等待，非 0 立即报错，
        // 否则用户要等满 startup-timeout 才看到“启动超时”。
        boolean exited = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
        if (exited && p.exitValue() != 0) {
            String tail = tailOf(logFile, 600);
            throw new IllegalStateException("启动命令退出码 " + p.exitValue()
                    + (tail.isBlank() ? "" : "：" + tail));
        }
        log.info("组件 {} 启动器已拉起 pid={}（launcher 可能自行提权后退出）", d.getId(), p.pid());
        return new ComponentModel.Started(p.pid(), startInstant);
    }

    /**
     * 经 explorer.exe 中转：explorer 以用户的中等完整性令牌打开 .cmd，
     * 子进程不再继承后端的 Low 完整性（SnowLuma 会校验并拒绝低完整性进程连接 QQ）。
     */
    private ComponentModel.Started startViaExplorer(ComponentModel.ComponentDescriptor d, File workdir) throws Exception {
        Path logFile = Paths.get(System.getProperty("user.dir"), "logs", "components", d.getId() + ".log");
        Files.createDirectories(logFile.getParent());
        Path wrapper = Paths.get(System.getProperty("user.dir"), "logs", "components", d.getId() + "-launch.cmd");
        StringBuilder ps = new StringBuilder();
        ps.append("& '").append(d.getCommand().get(0).replace("'", "''")).append("'");
        for (int i = 1; i < d.getCommand().size(); i++) {
            ps.append(" '").append(d.getCommand().get(i).replace("'", "''")).append("'");
        }
        ps.append(" *>> '").append(logFile.toAbsolutePath().toString().replace("'", "''")).append("'");
        String content = "@echo off\r\n"
                + "cd /d \"" + workdir.getAbsolutePath() + "\"\r\n"
                + "powershell -NoProfile -WindowStyle Hidden -Command \"" + ps + "\"\r\n";
        Files.writeString(wrapper, content, java.nio.charset.StandardCharsets.UTF_8);

        Process p = new ProcessBuilder("explorer.exe", wrapper.toAbsolutePath().toString()).start();
        // explorer 对已存在窗口/路径常返回 1，退出码不可信；是否起来以 probe 为准
        p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
        log.info("组件 {} 经 explorer 以中等完整性启动（wrapper={}）", d.getId(), wrapper.getFileName());
        return new ComponentModel.Started(null, null);
    }

    @Override
    public void stop(ComponentModel.ComponentDescriptor d, ComponentModel.ComponentRecord record,
                     boolean allowPortFallback) throws Exception {
        // docker 这类外部容器：只执行 stopCommand，绝不按端口杀进程（端口后面是 docker-proxy）
        if (d.getStopStrategy() == ComponentModel.StopStrategy.COMMAND) {
            if (d.getStopCommand() == null || d.getStopCommand().isEmpty()) {
                throw new IllegalStateException("组件 " + d.getId() + " 未配置 stop-command");
            }
            ProcessBuilder pb = new ProcessBuilder(d.getStopCommand());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean done = p.waitFor(Math.max(5000, d.getStopTimeoutMs()),
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                throw new IllegalStateException("停止命令超时: " + String.join(" ", d.getStopCommand()));
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("停止命令退出码 " + p.exitValue()
                        + "：" + String.join(" ", d.getStopCommand()));
            }
            log.info("组件 {} 已执行停止命令: {}", d.getId(), String.join(" ", d.getStopCommand()));
            return;
        }
        // 既有语义：先结束守护进程，再结束 QQ，最后按端口兜底
        if (d.getProcessNames() != null) {
            for (String name : d.getProcessNames()) {
                exec("powershell", "-NoProfile", "-Command",
                        "Stop-Process -Name '" + name.replace("'", "''") + "' -Force -ErrorAction SilentlyContinue");
                exec("taskkill", "/F", "/T", "/IM", name + ".exe");
            }
        }
        for (Integer port : d.getPorts()) {
            Long pid = SupervisedRuntime.findPidByPort(port);
            if (pid != null) {
                exec("taskkill", "/T", "/F", "/PID", String.valueOf(pid));
                log.warn("组件 {} 按端口 {} 结束残留 PID={}", d.getId(), port, pid);
            }
        }
    }

    @Override
    public ComponentModel.ProbeResult probe(ComponentModel.ComponentDescriptor d) {
        return Probes.probe(d);
    }

    /** 读取日志尾部，用于把启动命令的失败原因带回接口。 */
    private String tailOf(Path logFile, int maxChars) {
        try {
            if (!Files.exists(logFile)) return "";
            String text = Files.readString(logFile, java.nio.charset.StandardCharsets.UTF_8);
            return text.length() <= maxChars ? text.trim()
                    : text.substring(text.length() - maxChars).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private File resolveWorkdir(ComponentModel.ComponentDescriptor d) throws Exception {
        if (d.getWorkdir() == null || d.getWorkdir().isBlank()) {
            return new File(System.getProperty("user.dir"));
        }
        File f = new File(d.getWorkdir());
        if (!f.isAbsolute()) {
            f = new File(System.getProperty("user.dir"), d.getWorkdir());
        }
        return f.getCanonicalFile();
    }

    private static void exec(String... cmd) {
        try {
            new ProcessBuilder(cmd).redirectErrorStream(true).start().waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            log.debug("执行 {} 失败: {}", String.join(" ", cmd), e.getMessage());
        }
    }
}
