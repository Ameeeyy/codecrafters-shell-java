import java.io.*;
import java.util.*;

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
                int last = jobList.size() - 1;
                for (int ji = 0; ji < jobList.size(); ji++) {
                    Job job = jobList.get(ji);
                    String marker = (ji == last) ? "+" : (ji == last - 1) ? "-" : " ";
                    String status = String.format("%-24s", "Running");
                    System.out.println("[" + job.number + "]" + marker + "  " + status + job.command);
                }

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
                        int jobNum = ++jobCounter;
                        long pid = proc.pid();
                        // Reconstruct command string with trailing &
                        String cmdStr = String.join(" ", commandParts) + " &";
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
    // Pipeline execution — supports built-ins at any position
    // -----------------------------------------------------------------------
    private static void runPipeline(List<List<String>> segments,
                                    PrintStream finalOut,
                                    PrintStream finalErr) throws Exception {
        int n = segments.size();

        // Build an array of pipe pairs: pipes[i] connects segment i → segment i+1
        // pipes[i][0] = read end, pipes[i][1] = write end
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

            // Determine this segment's stdin and stdout streams
            InputStream  segIn  = (i == 0)     ? null              : pipeReads[i - 1];
            OutputStream segOut = (i == n - 1) ? null              : pipeWrites[i];
            // null means "inherit" (terminal)

            if (BUILTINS.contains(cmd)) {
                // Run built-in in a thread, wiring streams manually
                final int    idx      = i;
                final List<String> segCopy = seg;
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
                        if (outStream != null) {
                            try { outStream.close(); } catch (IOException ignored) {}
                        }
                        if (inStream != null) {
                            try { inStream.close(); } catch (IOException ignored) {}
                        }
                    }
                });
                t.start();
                threads.add(t);

            } else {
                // External command
                ProcessBuilder pb = new ProcessBuilder(seg);
                pb.directory(new File(System.getProperty("user.dir")));
                pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                // stdin
                if (segIn == null) {
                    pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                }
                // stdout
                if (segOut == null) {
                    pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                }

                Process p = pb.start();
                processes.add(p);

                // Relay segIn → process stdin (if not inherited)
                if (segIn != null) {
                    final InputStream src = segIn;
                    final OutputStream dst = p.getOutputStream();
                    Thread relay = new Thread(() -> {
                        try {
                            pipe(src, dst);
                        } finally {
                            closeQuietly(dst);
                            closeQuietly(src);
                        }
                    });
                    relay.setDaemon(true);
                    relay.start();
                }

                // Relay process stdout → segOut (if not inherited)
                if (segOut != null) {
                    final InputStream src = p.getInputStream();
                    final OutputStream dst = segOut;
                    Thread relay = new Thread(() -> {
                        try {
                            pipe(src, dst);
                        } finally {
                            closeQuietly(dst);
                            closeQuietly(src);
                        }
                    });
                    relay.setDaemon(true);
                    relay.start();
                }
            }
        }

        // Wait for all threads and processes
        for (Thread t : threads)   t.join();
        for (Process p : processes) p.waitFor();
    }

    /** Execute a built-in command with explicit in/out streams (for pipeline use). */
    private static void runBuiltinInPipeline(List<String> seg,
                                              InputStream in,
                                              PrintStream out,
                                              PrintStream err) {
        String cmd = seg.get(0);
        switch (cmd) {
            case "echo":
                runEcho(seg, out);
                break;
            case "pwd":
                out.println(System.getProperty("user.dir"));
                break;
            case "type":
                if (seg.size() >= 2) runType(seg, out);
                break;
            case "cd":
                runCd(seg, err);
                break;
            case "jobs":
                int last = jobList.size() - 1;
                for (int ji = 0; ji < jobList.size(); ji++) {
                    Job job = jobList.get(ji);
                    String marker = (ji == last) ? "+" : (ji == last - 1) ? "-" : " ";
                    String status = String.format("%-24s", "Running");
                    out.println("[" + job.number + "]" + marker + "  " + status + job.command);
                }
                break;
            case "exit":
                System.exit(0);
                break;
            default:
                err.println(cmd + ": command not found");
        }
    }

    // -----------------------------------------------------------------------
    // Built-in implementations (stream-agnostic)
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
        String commandToCheck = parts.get(1);
        if (BUILTINS.contains(commandToCheck)) {
            out.println(commandToCheck + " is a shell builtin");
        } else {
            String pathDir = getPathCommand(commandToCheck);
            if (pathDir != null) {
                out.println(commandToCheck + " is " + pathDir);
            } else {
                out.println(commandToCheck + ": not found");
            }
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
        if (!targetDir.isAbsolute()) {
            targetDir = new File(System.getProperty("user.dir"), targetPath);
        }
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
            while ((len = src.read(buf)) != -1) {
                dst.write(buf, 0, len);
                dst.flush();
            }
        } catch (IOException ignored) {}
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
        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;
        boolean hasContent = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\\' && !inSingleQuotes) {
                if (inDoubleQuotes) {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '"' || next == '\\' || next == '$' || next == '`') {
                            currentArg.append(next); i++;
                        } else {
                            currentArg.append(c);
                        }
                        hasContent = true;
                    } else {
                        currentArg.append(c); hasContent = true;
                    }
                } else {
                    if (i + 1 < input.length()) {
                        currentArg.append(input.charAt(++i)); hasContent = true;
                    }
                }
            } else if (c == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes; hasContent = true;
            } else if (c == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes; hasContent = true;
            } else if (c == ' ' && !inSingleQuotes && !inDoubleQuotes) {
                if (currentArg.length() > 0 || hasContent) {
                    list.add(currentArg.toString());
                    currentArg.setLength(0);
                    hasContent = false;
                }
            } else {
                currentArg.append(c); hasContent = true;
            }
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