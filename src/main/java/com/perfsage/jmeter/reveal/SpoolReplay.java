package com.perfsage.jmeter.reveal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Sends spooled frames that a test could not deliver (Reveal down, token rejected, drain timeout) and
 * finishes their live runs. Already-acknowledged frames are gone from the spool and repeated frames are
 * ignored by Reveal, so replaying twice is safe.
 * <pre>java -jar perfsage-slo-reporter-1.0.0.jar &lt;spool-dir&gt; [--timeout-seconds N]</pre>
 * The token comes from the {@code REVEAL_TOKEN} environment variable only; it is never logged.
 */
public final class SpoolReplay {

    public record Outcome(Path dir, String runId, String producer, int framesBefore, boolean finished, String reportId,
                          String error, String warning) {
    }

    private SpoolReplay() {
    }

    public static List<Outcome> replay(Path root, String token, Duration timeout) throws IOException {
        List<Path> dirs = FrameSpool.findAll(root);
        if (dirs.isEmpty()) {
            throw new IOException("No Reveal Listener spool (" + FrameSpool.MANIFEST + ") found under " + root.toAbsolutePath());
        }
        List<Outcome> out = new ArrayList<>();
        for (Path dir : dirs) {
            FrameSpool spool;
            try {
                spool = FrameSpool.open(dir);
            } catch (IOException e) {
                out.add(new Outcome(dir, null, null, 0, false, null, e.getMessage(), null));
                continue;
            }
            int before = spool.pendingFrames();
            RevealClient client = new RevealClient(spool.revealUrl(), token, Duration.ofSeconds(30));
            LivePublisher p = new LivePublisher(client, spool, spool.producer(),
                    LivePublisher.Options.defaults(false, LivePublisher.DEFAULT_MAX_SPOOL_BYTES), reason -> { });
            p.start();
            LivePublisher.Result r = p.finish(timeout);
            out.add(new Outcome(dir, spool.runId(), spool.producer(), before, r.drained(), r.reportId(), r.error(), r.warning()));
        }
        return out;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1 && !(args.length == 3 && args[1].equals("--timeout-seconds"))) {
            System.err.println("Usage: java -jar perfsage-slo-reporter.jar <spool-dir> [--timeout-seconds N]");
            System.err.println("Sends frames left in a Reveal Listener spool. Token: REVEAL_TOKEN environment variable.");
            System.exit(2);
        }
        Path root = Path.of(args[0]);
        if (!Files.exists(root)) {
            System.err.println("Spool directory does not exist: " + root.toAbsolutePath());
            System.exit(2);
        }
        Duration timeout = Duration.ofSeconds(args.length == 3 ? Long.parseLong(args[2]) : 600);
        String token = System.getenv("REVEAL_TOKEN");
        int failed = 0;
        for (Outcome o : replay(root, token, timeout)) {
            if (o.finished()) {
                System.out.println("[PerfSage] Replayed " + o.framesBefore() + " frames for run " + o.runId()
                        + " (producer " + o.producer() + "); report " + o.reportId());
                if (o.warning() != null) {
                    System.out.println("[PerfSage] WARNING: " + o.warning());
                }
            } else {
                failed++;
                String what = o.runId() == null ? "spool " + o.dir()
                        : "run " + o.runId() + " (producer " + o.producer() + ")";
                System.out.println("[PerfSage] Replay of " + what + " did not finish: " + o.error()
                        + "; spool kept in " + o.dir());
            }
        }
        System.exit(failed == 0 ? 0 : 1);
    }
}
