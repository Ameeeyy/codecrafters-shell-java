import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Scanner;
import java.util.Set;

public class Main {

    static final Set<String> BUILTINS = new HashSet<>(
            Arrays.asList("echo", "exit", "pwd", "cd", "type", "jobs"));

    static int jobCounter = 0;

    static class Job {
        int    number;
        long   pid;
        String command;
        Process process;
        Job(int number, long pid, String command, Process process) {
            this.number = number; this.pid = pid;
            this.command = command; this.process = process;
        }
    }
    static final List<Job> jobList = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        while (true) {
            System.setOut(originalOut);
            System.setErr(originalErr);
            reapJobs(originalOut);  // auto-reap before every prompt
            System.out.print("$ ");

            String input = scanner.nextLine().trim();

            if (input.isEmpty()) continue;

            List<String> inputParts = parseArguments(input);
            if (inputParts.isEmpty()) continue;

            // --- Background job detection ---
            boolean runInBackground = false;
            if (!inputParts.isEmpty() && inputParts.get(inputParts.size() - 1).equals("&")) {
                runInBackground = true;
                inputParts = new ArrayList<>(inputParts.subList(0, inputParts.size() - 1));
            }

            // --- Pipeline detection ---
            List<List<String>> pipeSegments = new ArrayList<>();
            List<String> currentSegment = new ArrayList<>();
            for (String part : inputParts) {
                if (part.equals("|")) {
                    if (!currentSegment.isEmpty()) {
                        pipeSegments.add(currentSegment);
                        currentSegment = new ArrayList<>();
                    }
                } else {
                    currentSegment.add(part);
                }
            }
            if (!currentSegment.isEmpty()) pipeSegments.add(currentSegment);

            if (pipeSegments.size() > 1) {
                runPipeline(pipeSegments, originalOut, originalErr);
                continue;
            }

            // --- Single command (no pipeline) ---
            String stdoutFile = null;
            String stderrFile = null;
            boolean stdoutAppend = false;
            boolean stderrAppend = false;
            int redirectIndex = -1;

            for (int i = 0; i < inputParts.size(); i++) {
                String part = inputParts.get(i);
                if ((part.equals(">>") || part.equals("1>>")) && i + 1 < inputParts.size()) {
                    stdoutFile = inputParts.get(i + 1); stdoutAppend = true; redirectIndex = i; break;
                }
                if ((part.equals(">") || part.equals("1>")) && i + 1 < inputParts.size()) {
                    stdoutFile = inputParts.get(i + 1); redirectIndex = i; break;
                }
                if (part.equals("2>>") && i + 1 < inputParts.size()) {
                    stderrFile = inputParts.get(i + 1); stderrAppend = true; redirectIndex = i; break;
                }
                if (part.equals("2>") && i + 1 < inputParts.size()) {
                    stderrFile = inputParts.get(i + 1); redirectIndex = i; break;
                }
            }

            List<String> commandParts = inputParts;
            PrintStream fileOut = null;
            PrintStream fileErr = null;

            if (redirectIndex != -1) {
                commandParts = new ArrayList<>(inputParts.subList(0, redirectIndex));
            }

            if (stdoutFile != null) {
                File file = resolveFile(stdoutFile);
                mkparents(file);
                fileOut = new PrintStream(new FileOutputStream(file, stdoutAppend));
                System.setOut(fileOut);
            }
            if (stderrFile != null) {
                File errFile = resolveFile(stderrFile);
                mkparents(errFile);
                fileErr = new PrintStream(new FileOutputStream(errFile, stderrAppend));
                System.setErr(fileErr);
            }

            if (commandParts.isEmpty()) {
                closeQuietly(fileOut); closeQuietly(fileErr); continue;
            }

            String command = commandParts.get(0);

            if (command.equals("exit")) {
                closeQuietly(fileOut); closeQuietly(fileErr); break;

            } else if (command.equals("pwd")) {
                System.out.println(System.getProperty("user.dir"));

            } else if (command.equals("cd")) {
                runCd(commandParts, System.err);

            } else if (command.equals("echo")) {
                runEcho(commandParts, System.out);

            } else if (command.equals("jobs")) {
                printJobs(System.out);

            } else if (command.equals("type")) {
                if (commandParts.size() >= 2) runType(commandParts, System.out);

            } else {
                String executablePath = getPathCommand(command);
                if (executablePath != null) {
                    ProcessBuilder pb = new ProcessBuilder(commandParts);
                    pb.directory(new File(System.getProperty("user.dir")));

                    if (stdoutFile != null) {
                        File file = resolveFile(stdoutFile);
                        pb.redirectOutput(stdoutAppend
                                ? ProcessBuilder.Redirect.appendTo(file)
                                : ProcessBuilder.Redirect.to(file));
                    } else {
                        pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    }

                    if (stderrFile != null) {
                        File file = resolveFile(stderrFile);
                        pb.redirectError(stderrAppend
                                ? ProcessBuilder.Redirect.appendTo(file)
                                : ProcessBuilder.Redirect.to(file));
                    } else {
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    }

                    Process proc = pb.start();
                    if (runInBackground) {
                        int jobNum = nextJobNumber();
                        long pid = proc.pid();
                        // Store command WITHOUT trailing & (added dynamically per status)
                        String cmdStr = String.join(" ", commandParts);
                        jobList.add(new Job(jobNum, pid, cmdStr, proc));
                        System.out.println("[" + jobNum + "] " + pid);
                    } else {
                        proc.waitFor();
                    }
                } else {
                    System.err.println(command + ": command not found");
                }
            }

            closeQuietly(fileOut);
            closeQuietly(fileErr);
        }
    }

    // -----------------------------------------------------------------------
    // Jobs builtin — reaps completed jobs
    // -----------------------------------------------------------------------

    /** Auto-reap: prints Done lines for any exited jobs, then removes them. */
    private static void reapJobs(PrintStream out) {
        List<Job> doneJobs = new ArrayList<>();
        for (Job job : jobList) {
            if (isExited(job.process)) doneJobs.add(job);
        }
        if (doneJobs.isEmpty()) return;

        // Compute markers across the full current list (running + done)
        List<Job> allCurrent = new ArrayList<>(jobList);
        allCurrent.sort((a, b) -> a.number - b.number);
        int last = allCurrent.size() - 1;

        for (Job done : doneJobs) {
            int idx = allCurrent.indexOf(done);
            String marker = (idx == last) ? "+" : (idx == last - 1) ? "-" : " ";
            String status = String.format("%-24s", "Done");
            out.println("[" + done.number + "]" + marker + "  " + status + done.command);
        }
        jobList.removeAll(doneJobs);
    }

    private static void printJobs(PrintStream out) {
        // Snapshot all jobs and check which are done
        List<Job> doneJobs    = new ArrayList<>();
        List<Job> runningJobs = new ArrayList<>();
        for (Job job : jobList) {
            if (isExited(job.process)) doneJobs.add(job);
            else                       runningJobs.add(job);
        }

        // Display ALL jobs (running + done) interleaved in job-number order
        List<Job> displayList = new ArrayList<>(jobList);
        displayList.sort((a, b) -> a.number - b.number);
        int last = displayList.size() - 1;
        for (int ji = 0; ji < displayList.size(); ji++) {
            Job job = displayList.get(ji);
            String marker = (ji == last) ? "+" : (ji == last - 1) ? "-" : " ";
            if (doneJobs.contains(job)) {
                String status = String.format("%-24s", "Done");
                out.println("[" + job.number + "]" + marker + "  " + status + job.command);
            } else {
                String status = String.format("%-24s", "Running");
                out.println("[" + job.number + "]" + marker + "  " + status + job.command + " &");
            }
        }

        // Remove done jobs after display
        jobList.removeAll(doneJobs);
    }

    /** Check if process has exited. Retries briefly to handle timing races. */
    private static boolean isExited(Process process) {
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException e) {
            // Give the process a short window to fully exit before giving up
            try {
                return process.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    // -----------------------------------------------------------------------
    // Pipeline execution
    // -----------------------------------------------------------------------
    private static void runPipeline(List<List<String>> segments,
                                    PrintStream finalOut,
                                    PrintStream finalErr) throws Exception {
        int n = segments.size();

        PipedInputStream[]  pipeReads  = new PipedInputStream[n - 1];
        PipedOutputStream[] pipeWrites = new PipedOutputStream[n - 1];
        for (int i = 0; i < n - 1; i++) {
            pipeWrites[i] = new PipedOutputStream();
            pipeReads[i]  = new PipedInputStream(pipeWrites[i], 65536);
        }

        List<Thread>  threads   = new ArrayList<>();
        List<Process> processes = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            List<String> seg = segments.get(i);
            String cmd = seg.get(0);

            InputStream  segIn  = (i == 0)     ? null : pipeReads[i - 1];
            OutputStream segOut = (i == n - 1) ? null : pipeWrites[i];

            if (BUILTINS.contains(cmd)) {
                final List<String> segCopy   = seg;
                final InputStream  inStream  = segIn;
                final OutputStream outStream = segOut;

                Thread t = new Thread(() -> {
                    PrintStream out = (outStream != null)
                            ? new PrintStream(outStream, true)
                            : finalOut;
                    InputStream in = (inStream != null) ? inStream : System.in;
                    try {
                        runBuiltinInPipeline(segCopy, in, out, finalErr);
                    } finally {
                        if (outStream != null) try { outStream.close(); } catch (IOException ignored) {}
                        if (inStream  != null) try { inStream.close();  } catch (IOException ignored) {}
                    }
                });
                t.start();
                threads.add(t);

            } else {
                ProcessBuilder pb = new ProcessBuilder(seg);
                pb.directory(new File(System.getProperty("user.dir")));
                pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                if (segIn  == null) pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                if (segOut == null) pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);

                Process p = pb.start();
                processes.add(p);

                if (segIn != null) {
                    final InputStream src = segIn;
                    final OutputStream dst = p.getOutputStream();
                    Thread relay = new Thread(() -> {
                        try { pipe(src, dst); } finally { closeQuietly(dst); closeQuietly(src); }
                    });
                    relay.setDaemon(true);
                    relay.start();
                }

                if (segOut != null) {
                    final InputStream src = p.getInputStream();
                    final OutputStream dst = segOut;
                    Thread relay = new Thread(() -> {
                        try { pipe(src, dst); } finally { closeQuietly(dst); closeQuietly(src); }
                    });
                    relay.setDaemon(true);
                    relay.start();
                }
            }
        }

        for (Thread t : threads)    t.join();
        for (Process p : processes) p.waitFor();
    }

    private static void runBuiltinInPipeline(List<String> seg,
                                              InputStream in,
                                              PrintStream out,
                                              PrintStream err) {
        switch (seg.get(0)) {
            case "echo":  runEcho(seg, out); break;
            case "pwd":   out.println(System.getProperty("user.dir")); break;
            case "type":  if (seg.size() >= 2) runType(seg, out); break;
            case "cd":    runCd(seg, err); break;
            case "jobs":  printJobs(out); break;
            case "exit":  System.exit(0); break;
            default:      err.println(seg.get(0) + ": command not found");
        }
    }

    // -----------------------------------------------------------------------
    // Built-in implementations
    // -----------------------------------------------------------------------
    private static void runEcho(List<String> parts, PrintStream out) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < parts.size(); i++) {
            sb.append(parts.get(i));
            if (i < parts.size() - 1) sb.append(" ");
        }
        out.println(sb.toString());
    }

    private static void runType(List<String> parts, PrintStream out) {
        String cmd = parts.get(1);
        if (BUILTINS.contains(cmd)) {
            out.println(cmd + " is a shell builtin");
        } else {
            String path = getPathCommand(cmd);
            out.println(path != null ? cmd + " is " + path : cmd + ": not found");
        }
    }

    private static void runCd(List<String> parts, PrintStream err) {
        String targetPath = parts.size() > 1 ? parts.get(1) : System.getenv("HOME");
        if (targetPath.equals("~")) {
            targetPath = System.getenv("HOME");
        } else if (targetPath.startsWith("~/")) {
            targetPath = System.getenv("HOME") + targetPath.substring(1);
        }
        File targetDir = new File(targetPath);
        if (!targetDir.isAbsolute()) targetDir = new File(System.getProperty("user.dir"), targetPath);
        try {
            targetDir = targetDir.getCanonicalFile();
            if (targetDir.exists() && targetDir.isDirectory()) {
                System.setProperty("user.dir", targetDir.getAbsolutePath());
            } else {
                err.println("cd: " + targetPath + ": No such file or directory");
            }
        } catch (Exception e) {
            err.println("cd: " + targetPath + ": No such file or directory");
        }
    }

    // -----------------------------------------------------------------------
    // Utilities
    // -----------------------------------------------------------------------
    private static void pipe(InputStream src, OutputStream dst) {
        try {
            byte[] buf = new byte[4096];
            int len;
            while ((len = src.read(buf)) != -1) { dst.write(buf, 0, len); dst.flush(); }
        } catch (IOException ignored) {}
    }

    /** Returns the smallest positive integer not already used as a job number. */
    private static int nextJobNumber() {
        Set<Integer> used = new HashSet<>();
        for (Job j : jobList) used.add(j.number);
        int n = 1;
        while (used.contains(n)) n++;
        return n;
    }

    private static File resolveFile(String path) {
        File f = new File(path);
        return f.isAbsolute() ? f : new File(System.getProperty("user.dir"), path);
    }

    private static void mkparents(File f) {
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) {}
    }

    private static List<String> parseArguments(String input) {
        List<String> list = new ArrayList<>();
        StringBuilder currentArg = new StringBuilder();
        boolean inSingleQuotes = false, inDoubleQuotes = false, hasContent = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\\' && !inSingleQuotes) {
                if (inDoubleQuotes) {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '"' || next == '\\' || next == '$' || next == '`') {
                            currentArg.append(next); i++;
                        } else { currentArg.append(c); }
                        hasContent = true;
                    } else { currentArg.append(c); hasContent = true; }
                } else {
                    if (i + 1 < input.length()) { currentArg.append(input.charAt(++i)); hasContent = true; }
                }
            } else if (c == '\'' && !inDoubleQuotes) { inSingleQuotes = !inSingleQuotes; hasContent = true;
            } else if (c == '"'  && !inSingleQuotes) { inDoubleQuotes = !inDoubleQuotes; hasContent = true;
            } else if (c == ' '  && !inSingleQuotes && !inDoubleQuotes) {
                if (currentArg.length() > 0 || hasContent) {
                    list.add(currentArg.toString()); currentArg.setLength(0); hasContent = false;
                }
            } else { currentArg.append(c); hasContent = true; }
        }
        if (currentArg.length() > 0 || hasContent) list.add(currentArg.toString());
        return list;
    }

    private static String getPathCommand(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                File file = new File(dir, command);
                if (file.exists() && file.canExecute()) return file.getAbsolutePath();
            }
        }
        return null;
    }
}