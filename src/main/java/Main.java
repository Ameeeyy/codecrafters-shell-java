import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Scanner;
import java.util.ArrayList;
import java.util.List;

public class Main {
    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        while (true) {
            System.setOut(originalOut);
            System.setErr(originalErr);
            System.out.print("$ ");

            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            List<String> inputParts = parseArguments(input);

            if (inputParts.isEmpty()) {
                continue;
            }

            // --- Pipeline detection ---
            // Split inputParts on unquoted '|' tokens into segments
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
            if (!currentSegment.isEmpty()) {
                pipeSegments.add(currentSegment);
            }

            if (pipeSegments.size() > 1) {
                // Execute pipeline
                runPipeline(pipeSegments);
                continue;
            }

            // --- Single command (no pipeline) ---
            String stdoutFile = null;
            String stderrFile = null;
            boolean stdoutAppend = false;
            boolean stderrAppend = false;
            int redirectIndex = -1;

            // Detect redirect operators (longer operators checked first to avoid prefix matches)
            for (int i = 0; i < inputParts.size(); i++) {
                String part = inputParts.get(i);

                if ((part.equals(">>") || part.equals("1>>")) && i + 1 < inputParts.size()) {
                    stdoutFile = inputParts.get(i + 1);
                    stdoutAppend = true;
                    redirectIndex = i;
                    break;
                }

                if ((part.equals(">") || part.equals("1>")) && i + 1 < inputParts.size()) {
                    stdoutFile = inputParts.get(i + 1);
                    redirectIndex = i;
                    break;
                }

                if (part.equals("2>>") && i + 1 < inputParts.size()) {
                    stderrFile = inputParts.get(i + 1);
                    stderrAppend = true;
                    redirectIndex = i;
                    break;
                }

                if (part.equals("2>") && i + 1 < inputParts.size()) {
                    stderrFile = inputParts.get(i + 1);
                    redirectIndex = i;
                    break;
                }
            }

            List<String> commandParts = inputParts;
            PrintStream fileOut = null;
            PrintStream fileErr = null;

            if (redirectIndex != -1) {
                commandParts = new ArrayList<>(inputParts.subList(0, redirectIndex));
            }

            // Set up stdout redirection
            if (stdoutFile != null) {
                File file = new File(stdoutFile);
                if (!file.isAbsolute()) {
                    file = new File(System.getProperty("user.dir"), stdoutFile);
                }
                File parent = file.getParentFile();
                if (parent != null) parent.mkdirs();

                fileOut = new PrintStream(new FileOutputStream(file, stdoutAppend));
                System.setOut(fileOut);
            }

            // Set up stderr redirection
            if (stderrFile != null) {
                File errFile = new File(stderrFile);
                if (!errFile.isAbsolute()) {
                    errFile = new File(System.getProperty("user.dir"), stderrFile);
                }
                File parent = errFile.getParentFile();
                if (parent != null) parent.mkdirs();

                fileErr = new PrintStream(new FileOutputStream(errFile, stderrAppend));
                System.setErr(fileErr);
            }

            if (commandParts.isEmpty()) {
                if (fileOut != null) fileOut.close();
                if (fileErr != null) fileErr.close();
                continue;
            }

            String command = commandParts.get(0);

            if (command.equals("exit")) {
                if (fileOut != null) fileOut.close();
                if (fileErr != null) fileErr.close();
                break;
            }

            else if (command.equals("pwd")) {
                System.out.println(System.getProperty("user.dir"));
            }

            else if (command.equals("cd")) {
                String targetPath = commandParts.size() > 1
                        ? commandParts.get(1)
                        : System.getenv("HOME");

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
                        System.err.println("cd: " + targetPath + ": No such file or directory");
                    }
                } catch (Exception e) {
                    System.err.println("cd: " + targetPath + ": No such file or directory");
                }
            }

            else if (command.equals("echo")) {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < commandParts.size(); i++) {
                    sb.append(commandParts.get(i));
                    if (i < commandParts.size() - 1) sb.append(" ");
                }
                System.out.println(sb.toString());
            }

            else if (command.equals("type")) {
                if (commandParts.size() < 2) {
                    if (fileOut != null) fileOut.close();
                    if (fileErr != null) fileErr.close();
                    continue;
                }

                String commandToCheck = commandParts.get(1);

                if (commandToCheck.equals("echo")
                        || commandToCheck.equals("exit")
                        || commandToCheck.equals("type")
                        || commandToCheck.equals("pwd")
                        || commandToCheck.equals("cd")) {
                    System.out.println(commandToCheck + " is a shell builtin");
                } else {
                    String pathDir = getPathCommand(commandToCheck);
                    if (pathDir != null) {
                        System.out.println(commandToCheck + " is " + pathDir);
                    } else {
                        System.out.println(commandToCheck + ": not found");
                    }
                }
            }

            else {
                String executablePath = getPathCommand(command);

                if (executablePath != null) {
                    ProcessBuilder pb = new ProcessBuilder(commandParts);
                    pb.directory(new File(System.getProperty("user.dir")));

                    if (stdoutFile != null) {
                        File file = new File(stdoutFile);
                        if (!file.isAbsolute()) {
                            file = new File(System.getProperty("user.dir"), stdoutFile);
                        }
                        if (stdoutAppend) {
                            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(file));
                        } else {
                            pb.redirectOutput(ProcessBuilder.Redirect.to(file));
                        }
                    } else {
                        pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    }

                    if (stderrFile != null) {
                        File file = new File(stderrFile);
                        if (!file.isAbsolute()) {
                            file = new File(System.getProperty("user.dir"), stderrFile);
                        }
                        if (stderrAppend) {
                            pb.redirectError(ProcessBuilder.Redirect.appendTo(file));
                        } else {
                            pb.redirectError(ProcessBuilder.Redirect.to(file));
                        }
                    } else {
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    }

                    Process process = pb.start();
                    process.waitFor();

                } else {
                    System.err.println(command + ": command not found");
                }
            }

            if (fileOut != null) fileOut.close();
            if (fileErr != null) fileErr.close();
        }
    }

    /**
     * Run a pipeline of two or more external commands, wiring stdout of each
     * to stdin of the next. The last command inherits the shell's stdout/stderr.
     */
    private static void runPipeline(List<List<String>> segments) throws Exception {
        int n = segments.size();
        List<Process> processes = new ArrayList<>();

        Process prevProcess = null;

        for (int i = 0; i < n; i++) {
            List<String> seg = segments.get(i);
            ProcessBuilder pb = new ProcessBuilder(seg);
            pb.directory(new File(System.getProperty("user.dir")));
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);

            if (i == 0) {
                // First command: stdin from terminal, stdout piped to next
                pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                // stdout will be a pipe — don't set INHERIT, leave default (PIPE)
            } else {
                // Middle/last commands: stdin comes from previous process's stdout
                // handled below by connecting streams
            }

            if (i == n - 1) {
                // Last command: stdout goes to terminal
                pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
            }
            // For non-last commands stdout stays as PIPE (default)

            Process p = pb.start();
            processes.add(p);

            // Wire previous process stdout → this process stdin via a relay thread
            if (prevProcess != null) {
                final InputStream src = prevProcess.getInputStream();
                final OutputStream dst = p.getOutputStream();
                Thread relay = new Thread(() -> {
                    try {
                        byte[] buf = new byte[4096];
                        int len;
                        while ((len = src.read(buf)) != -1) {
                            dst.write(buf, 0, len);
                            dst.flush();
                        }
                    } catch (IOException ignored) {
                    } finally {
                        try { dst.close(); } catch (IOException ignored) {}
                    }
                });
                relay.setDaemon(true);
                relay.start();
            }

            prevProcess = p;
        }

        // Wait for all processes to finish
        for (Process p : processes) {
            p.waitFor();
        }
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
                        char nextChar = input.charAt(i + 1);
                        if (nextChar == '"' || nextChar == '\\' || nextChar == '$' || nextChar == '`') {
                            currentArg.append(nextChar);
                            i++;
                        } else {
                            currentArg.append(c);
                        }
                        hasContent = true;
                    } else {
                        currentArg.append(c);
                        hasContent = true;
                    }
                } else {
                    if (i + 1 < input.length()) {
                        i++;
                        currentArg.append(input.charAt(i));
                        hasContent = true;
                    }
                }
            } else if (c == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
                hasContent = true;
            } else if (c == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
                hasContent = true;
            } else if (c == ' ' && !inSingleQuotes && !inDoubleQuotes) {
                if (currentArg.length() > 0 || hasContent) {
                    list.add(currentArg.toString());
                    currentArg.setLength(0);
                    hasContent = false;
                }
            } else {
                currentArg.append(c);
                hasContent = true;
            }
        }

        if (currentArg.length() > 0 || hasContent) {
            list.add(currentArg.toString());
        }

        return list;
    }

    private static String getPathCommand(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            String[] directories = pathEnv.split(File.pathSeparator);
            for (String dir : directories) {
                File file = new File(dir, command);
                if (file.exists() && file.canExecute()) {
                    return file.getAbsolutePath();
                }
            }
        }
        return null;
    }
}